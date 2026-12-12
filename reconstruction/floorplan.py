"""Conservative, scale-preserving plan projection from reconstructed observations.

No room polygon or unseen surface is synthesized. Gaussian centres supply dense
evidence; sufficiently flat Gaussian covariance axes help reject horizontal
furniture. Wall candidates also need vertical extent and contiguous support.
Only NumPy is required, and large binary PLY files are sampled through a memmap.
"""
from __future__ import annotations

import math
from pathlib import Path

import numpy as np

MAX_SAMPLES = 140_000
MAX_PLAN_POINTS = 9_000
_PLY_TYPES = {"char": "i1", "int8": "i1", "uchar": "u1", "uint8": "u1",
              "short": "i2", "int16": "i2", "ushort": "u2", "uint16": "u2",
              "int": "i4", "int32": "i4", "uint": "u4", "uint32": "u4",
              "float": "f4", "float32": "f4", "double": "f8", "float64": "f8"}


def _unit(value):
    try:
        value = np.asarray(value, dtype=float)
    except (ValueError, TypeError):
        return None
    if value.shape != (3,) or not np.isfinite(value).all():
        return None
    norm = np.linalg.norm(value)
    return value / norm if norm > 1e-10 else None


def _read_ply(path):
    with path.open("rb") as handle:
        if handle.readline().strip() != b"ply":
            raise ValueError("Invalid PLY signature")
        properties, count, encoding, element = [], 0, None, None
        for _ in range(256):
            fields = handle.readline(4096).decode("ascii").strip().split()
            if not fields:
                raise ValueError("Incomplete PLY header")
            if fields[0] == "format":
                encoding = fields[1]
            elif fields[0] == "element":
                element = fields[1]
                if element == "vertex":
                    count = int(fields[2])
                elif not properties:
                    raise ValueError("Vertex data must be first")
            elif fields[0] == "property" and element == "vertex":
                if len(fields) != 3 or fields[1] not in _PLY_TYPES:
                    raise ValueError("Unsupported PLY vertex property")
                properties.append((fields[2], _PLY_TYPES[fields[1]]))
            elif fields[0] == "end_header":
                break
        else:
            raise ValueError("Oversized PLY header")
        names = [name for name, _ in properties]
        if count <= 0 or not {"x", "y", "z"}.issubset(names) or len(set(names)) != len(names):
            raise ValueError("Missing PLY vertices")
        stride = max(1, math.ceil(count / MAX_SAMPLES))
        needed = {"x", "y", "z", "opacity", "scale_0", "scale_1", "scale_2",
                  "rot_0", "rot_1", "rot_2", "rot_3", "nx", "ny", "nz"}
        if encoding in {"binary_little_endian", "binary_big_endian"}:
            endian = "<" if encoding == "binary_little_endian" else ">"
            dtype = np.dtype([(name, endian + kind) for name, kind in properties])
            if path.stat().st_size < handle.tell() + count * dtype.itemsize:
                raise ValueError("Truncated PLY vertices")
            mapped = np.memmap(path, dtype=dtype, mode="r", offset=handle.tell(), shape=(count,))
            # Copies only the small selected fields, never the SH coefficients.
            values = {name: np.asarray(mapped[name][::stride], dtype=float).copy()
                      for name in names if name in needed}
            del mapped
        elif encoding == "ascii":
            rows = []
            indices = [i for i, name in enumerate(names) if name in needed]
            for index in range(count):
                line = handle.readline()
                if not line:
                    raise ValueError("Truncated PLY vertices")
                if index % stride == 0:
                    fields = line.split()
                    rows.append([float(fields[i]) for i in indices])
            data = np.asarray(rows)
            values = {names[index]: data[:, col] for col, index in enumerate(indices)}
        else:
            raise ValueError("Unsupported PLY encoding")
    points = np.column_stack([values[key] for key in ("x", "y", "z")])
    keep = np.isfinite(points).all(axis=1)
    if "opacity" in values:
        # Standard Gaussian PLY stores opacity logits, not alpha.
        keep &= np.isfinite(values["opacity"]) & (values["opacity"] > -0.62)
    normals, weights = np.zeros_like(points), np.zeros(len(points))
    if all(key in values for key in ("scale_0", "scale_1", "scale_2", "rot_0", "rot_1", "rot_2", "rot_3")):
        scales = np.column_stack([values[f"scale_{i}"] for i in range(3)])
        quat = np.column_stack([values[f"rot_{i}"] for i in range(4)])
        qnorm = np.linalg.norm(quat, axis=1)
        valid = np.isfinite(scales).all(axis=1) & np.isfinite(quat).all(axis=1) & (qnorm > 1e-8)
        quat = np.divide(quat, qnorm[:, None], out=np.zeros_like(quat), where=qnorm[:, None] > 1e-8)
        w, x, y, z = quat.T
        columns = np.stack([
            np.column_stack([1-2*y*y-2*z*z, 2*x*y+2*w*z, 2*x*z-2*w*y]),
            np.column_stack([2*x*y-2*w*z, 1-2*x*x-2*z*z, 2*y*z+2*w*x]),
            np.column_stack([2*x*z+2*w*y, 2*y*z-2*w*x, 1-2*x*x-2*y*y]),
        ], axis=1)
        normals = columns[np.arange(len(points)), np.argmin(scales, axis=1)]
        ordered = np.sort(scales, axis=1)
        weights = np.clip(1 - np.exp(np.clip(ordered[:, 0] - ordered[:, 1], -30, 0)), 0, 1)
        weights[~valid | (weights < 0.5)] = 0
    elif all(key in values for key in ("nx", "ny", "nz")):
        normals = np.column_stack([values[key] for key in ("nx", "ny", "nz")])
        length = np.linalg.norm(normals, axis=1)
        good = np.isfinite(normals).all(axis=1) & (length > 1e-8)
        normals = np.divide(normals, length[:, None], out=np.zeros_like(normals), where=good[:, None])
        weights[good] = 1
    return points[keep], normals[keep], weights[keep]


def _read_sparse(path):
    points = []
    # Text COLMAP points are small in normal jobs. Reservoir sampling bounds
    # memory even if a different reconstruction contains millions of points.
    rng = np.random.default_rng(7)
    count = 0
    with path.open(encoding="utf-8") as handle:
        for line in handle:
            if not line.strip() or line.lstrip().startswith("#"):
                continue
            fields = line.split()
            if len(fields) < 8:
                continue
            try:
                point = [float(value) for value in fields[1:4]]
                error = float(fields[7])
            except ValueError:
                continue
            if not np.isfinite(point).all() or not math.isfinite(error) or error > 4:
                continue
            count += 1
            if len(points) < MAX_SAMPLES:
                points.append(point)
            else:
                index = int(rng.integers(count))
                if index < MAX_SAMPLES:
                    points[index] = point
    array = np.asarray(points, dtype=float).reshape(-1, 3)
    return array, np.zeros_like(array), np.zeros(len(array))


def _basis(up):
    seed = np.eye(3)[np.argmin(np.abs(up))]
    x = _unit(seed - up * np.dot(seed, up))
    return x, np.cross(up, x)


def _dominant_normals(normals, weights):
    keep = weights > 0.5
    normals, weights = normals[keep], weights[keep]
    if len(normals) < 100:
        return []
    stride = max(1, len(normals) // 10_000)
    normals, weights = normals[::stride], weights[::stride]
    candidates = normals[np.linspace(0, len(normals) - 1, min(80, len(normals))).astype(int)]
    remaining = weights.copy()
    groups = []
    for _ in range(8):
        agreement = np.abs(normals @ candidates.T) > math.cos(math.radians(12))
        scores = remaining @ agreement
        best = int(np.argmax(scores))
        if scores[best] < weights.sum() * 0.035:
            break
        members = agreement[:, best] & (remaining > 0)
        selected = normals[members]
        covariance = (selected * remaining[members, None]).T @ selected
        direction = np.linalg.eigh(covariance)[1][:, -1]
        groups.append((direction, float(scores[best])))
        remaining[members] = 0
    return groups


def _level_camera_axis(scene):
    """Pitch changes with gaze. The right axes of upright views stay horizontal."""
    rights, ups = [], []
    for camera in scene.get("cameras", []):
        if not isinstance(camera, dict):
            continue
        up = _unit(camera.get("up"))
        try:
            target = np.asarray(camera.get("target"), dtype=float)
            position = np.asarray(camera.get("position"), dtype=float)
        except (TypeError, ValueError):
            continue
        if up is None or target.shape != (3,) or position.shape != (3,):
            continue
        right = _unit(np.cross(target - position, up))
        if right is not None:
            rights.append(right)
            ups.append(up)
    if len(rights) < 12:
        return None
    _, singular, vectors = np.linalg.svd(rights, full_matrices=False)
    # A straight path looking one way or a rolling camera is underconstrained.
    if singular[1] < .25 * singular[0] or singular[2] > .04 * singular[1]:
        return None
    axis = vectors[-1]
    alignment = np.median(np.asarray(ups) @ axis)
    return axis * np.sign(alignment) if abs(alignment) > .85 else None


def _gravity(scene, normals, weights, warnings):
    explicit = _unit(scene.get("up"))
    if explicit is not None:
        return explicit
    level = _level_camera_axis(scene)
    if level is not None:
        warnings.append("Hochrichtung aus der Kamerabewegung geschätzt. Prüfe, ob die Aufnahme waagerecht ausgerichtet war.")
        return level
    ups = [_unit(camera.get("up")) for camera in scene.get("cameras", []) if isinstance(camera, dict)]
    ups = [value for value in ups if value is not None]
    if ups:
        reference = ups[len(ups) // 2]
        aligned = np.asarray([value if np.dot(value, reference) >= 0 else -value for value in ups])
        initial = _unit(np.median(aligned, axis=0))
    else:
        initial = np.array([0., 1., 0.])
        warnings.append("Keine verlässliche Kamerahochrichtung verfügbar; die Projektionsebene ist unsicher.")
    groups = _dominant_normals(normals, weights)
    candidates = [initial]
    candidates.extend(direction for direction, _ in groups)
    candidates.extend(np.cross(a[0], b[0]) for i, a in enumerate(groups) for b in groups[i + 1:])

    def score(up):
        return sum(weight * max(math.exp(-((abs(np.dot(direction, up)) / 0.12) ** 2)),
                                math.exp(-(((1 - abs(np.dot(direction, up))) / 0.035) ** 2)))
                   for direction, weight in groups)

    best, best_score = initial, score(initial)
    for candidate in candidates:
        candidate = _unit(candidate)
        if candidate is None:
            continue
        if np.dot(candidate, initial) < 0:
            candidate = -candidate
        alignment = np.dot(candidate, initial)
        if alignment < math.cos(math.radians(35)):
            continue
        candidate_score = score(candidate) * (0.95 + 0.05 * alignment)
        if candidate_score > best_score * 1.03:
            best, best_score = candidate, candidate_score
    warnings.append("Hochrichtung aus Kameras und rekonstruierten Flächen geschätzt; kein vermessener Grundriss.")
    return best


def _manhattan(points, normals, weights, up):
    x, y = _basis(up)
    usable = (weights > 0.5) & (np.abs(normals @ up) < 0.3)
    if np.count_nonzero(usable) >= 100:
        theta = np.arctan2(normals[usable] @ y, normals[usable] @ x) % (np.pi / 2)
        bins = np.minimum((theta / (np.pi / 2) * 90).astype(int), 89)
        hist = np.bincount(bins, weights=weights[usable], minlength=90)
        smooth = sum(np.roll(hist, shift) for shift in range(-4, 5))
        angle = (int(np.argmax(smooth)) + 0.5) * np.pi / 180
        distance = np.abs((theta - angle + np.pi / 4) % (np.pi / 2) - np.pi / 4)
        chosen = distance < np.deg2rad(10)
        value = np.sum(weights[usable][chosen] * np.exp(theta[chosen] * 4j))
        angle = float(np.angle(value) / 4)
        proposed = math.cos(angle) * x + math.sin(angle) * y
        if _normal_coherence(normals, weights, (proposed, np.cross(up, proposed))) >= 0.55:
            return proposed, np.cross(up, proposed)
    # Covariance normals from short or weakly constrained videos can point in
    # arbitrary directions. In that case use measured point concentration.
    xy = np.column_stack([points @ x, points @ y])
    xy = xy[::max(1, len(xy) // 20_000)]
    span = float(np.max(np.ptp(np.percentile(xy, [2, 98], axis=0), axis=0)))
    if span < 1e-8:
        return x, y
    # Refine the direction using adjacent bins as well, so the estimate is
    # less sensitive to which side of a bin boundary a plane falls on.
    low, high = np.percentile(xy, [2, 98], axis=0)
    xy = xy[np.all((xy > low - .1 * span) & (xy < high + .1 * span), axis=1)]

    def concentration(degrees):
        candidate = math.radians(degrees)
        rotated = xy @ np.array([[math.cos(candidate), -math.sin(candidate)],
                                 [math.sin(candidate), math.cos(candidate)]])
        score = 0.
        for values in rotated.T:
            counts = np.bincount(((values - values.min()) * 300 / span).astype(int))
            score += float(counts @ counts + counts[:-1] @ counts[1:])
        return score

    coarse = max(range(0, 90, 2), key=concentration)
    angle = math.radians(max(np.arange(coarse-2, coarse+2.01, .1), key=concentration))
    axis_x = math.cos(angle) * x + math.sin(angle) * y
    return axis_x, np.cross(up, axis_x)


def _normal_coherence(normals, weights, axes):
    keep = weights > 0.5
    if np.count_nonzero(keep) < 100:
        return 0.
    basis = np.column_stack([*axes, np.cross(*axes)])
    aligned = np.max(np.abs(normals[keep] @ basis), axis=1) > math.cos(math.radians(20))
    return float(np.average(aligned, weights=weights[keep]))


def _wall_segments(xyh, normals, weights, axes):
    lo, hi = np.percentile(xyh, [1, 99], axis=0)
    span = float(max(hi[0] - lo[0], hi[1] - lo[1]))
    height = float(hi[2] - lo[2])
    if span < 1e-8 or height < span * 0.035:
        return []
    cell = span / 180
    hbin = np.clip(((xyh[:, 2] - lo[2]) / height * 16).astype(int), 0, 15)
    walls = []
    has_normals = _normal_coherence(normals, weights, axes) >= 0.55
    for normal_axis in (0, 1):
        along_axis = 1 - normal_axis
        keep = np.ones(len(xyh), dtype=bool)
        if has_normals:
            keep = (weights > 0.5) & (np.abs(normals @ axes[normal_axis]) > math.cos(math.radians(22)))
        if np.count_nonzero(keep) < 100:
            continue
        points, heights = xyh[keep], hbin[keep]
        distance = np.floor((points[:, normal_axis] - lo[normal_axis]) / cell).astype(int)
        along = np.floor((points[:, along_axis] - lo[along_axis]) / cell).astype(int)
        voxels = np.unique(np.column_stack([distance, along, heights]), axis=0)
        # Floor/ceiling points and doorway lintels otherwise dominate this
        # histogram, especially in sparse models with textured horizontal areas.
        voxels = voxels[(voxels[:, 2] >= 4) & (voxels[:, 2] <= 11)]
        if not len(voxels):
            continue
        lower = int(voxels[:, 0].min())
        histogram = np.bincount(voxels[:, 0] - lower)
        smoothed = np.convolve(histogram, np.ones(3), mode="same")
        background = float(np.median(smoothed))
        mad = float(np.median(np.abs(smoothed - background)))
        threshold = max(35., background * 2.2, background + 3 * max(mad, 1))
        remaining = smoothed.copy()
        for _ in range(14):
            peak = int(np.argmax(remaining))
            strength = float(remaining[peak])
            if strength < threshold:
                break
            remaining[max(0, peak - 4):peak + 5] = 0
            neighbors = np.concatenate([smoothed[max(0, peak - 12):max(0, peak - 3)],
                                        smoothed[peak + 4:peak + 13]])
            if len(neighbors) and strength < max(1., float(np.median(neighbors))) * 1.65:
                # A broad occupied volume is not evidence for a thin wall.
                continue
            centre = lo[normal_axis] + (peak + lower + 0.5) * cell
            close = np.abs(points[:, normal_axis] - centre) <= cell * 1.6
            if np.count_nonzero(close) < 35:
                continue
            offset = float(np.median(points[close, normal_axis]))
            residual = np.abs(points[:, normal_axis] - offset)
            tolerance = min(cell * 1.6, max(cell * 0.35, float(np.median(residual[close])) * 2.5))
            close = residual <= tolerance
            selected = points[close]
            # Wider bins tolerate uneven texture, but unsupported bins always
            # split segments: doorways and missing portions remain open.
            step = cell * (2 if has_normals else 3)
            indices = np.floor((selected[:, along_axis] - lo[along_axis]) / step).astype(int)
            levels = heights[close]
            unique = np.unique(np.column_stack([indices, levels]), axis=0)
            bins, counts = np.unique(unique[:, 0], return_counts=True)
            low_h = np.full(len(bins), 16)
            high_h = np.zeros(len(bins), dtype=int)
            positions = np.searchsorted(bins, unique[:, 0])
            np.minimum.at(low_h, positions, unique[:, 1])
            np.maximum.at(high_h, positions, unique[:, 1])
            mid = (unique[:, 1] >= 5) & (unique[:, 1] <= 10)
            mid_levels = np.bincount(positions[mid], minlength=len(bins))
            # A lintel plus a floor point must not fill a doorway. Require
            # observations through the middle height band as well as extent.
            supported = bins[(counts >= 5) & ((high_h - low_h) >= 5) & (mid_levels >= 2)]
            if not len(supported):
                continue
            runs = np.split(supported, np.where(np.diff(supported) != 1)[0] + 1)
            for run in runs:
                run_points = selected[(indices >= run[0]) & (indices <= run[-1])]
                start, end = np.percentile(run_points[:, along_axis], [1, 99])
                length = float(end - start)
                if len(run) < 3 or length < max(cell * 6, span * 0.07):
                    continue
                a, b = [0., 0.], [0., 0.]
                a[normal_axis] = b[normal_axis] = offset
                a[along_axis], b[along_axis] = float(start), float(end)
                confidence = min(0.94 if has_normals else 0.69, 0.35 + min(0.25, length / span) +
                                 min(0.2, strength / max(threshold, 1) * 0.07) + (0.1 if has_normals else 0))
                # Avoid almost-identical parallel detections around thick splats.
                if any(abs(wall["a"][normal_axis] - offset) < cell * 4 and
                       abs(wall["a"][normal_axis] - wall["b"][normal_axis]) < 1e-8 and
                       min(wall["b"][along_axis], end) > max(wall["a"][along_axis], start) for wall in walls):
                    continue
                walls.append({"a": a, "b": b, "confidence": round(confidence, 3)})
    return walls


def build_plan(directory: Path, scene: dict) -> dict:
    """Return JSON-ready observed plan geometry in the original world units."""
    warnings = ["Nur beobachtete Flächen: Lücken bleiben offen. Außenaufnahmen zeigen keine Innenwände.",
                "Automatische Wandkandidaten können hohe Möbel enthalten; mehrere Höhenlagen werden in eine Ebene projiziert."]
    points, normals, weights = np.empty((0, 3)), np.empty((0, 3)), np.empty(0)
    directory = Path(directory)
    scale = scene.get("metersPerUnit")
    if isinstance(scale, bool) or not isinstance(scale, (int, float)) or not math.isfinite(scale) or scale <= 0:
        scale = None
    sparse = directory / "camera-model" / "points3D.txt"
    dense = directory / "model.ply"
    prefer_sparse = ((scale is not None and _unit(scene.get("up")) is not None)
                     or _level_camera_axis(scene) is not None)
    paths = (sparse, dense) if prefer_sparse else (dense, sparse)
    lidar = scene.get("source", {}).get("tracking") == "lidar"
    if lidar:
        # A learned Gaussian may move to improve its color. Do not measure it.
        from rgbd import measured_surfaces, vertical_surfaces
        points, normals, weights = measured_surfaces(directory)
        if len(points) > MAX_SAMPLES:
            selected = np.random.default_rng(42).choice(len(points), MAX_SAMPLES, replace=False)
            points, normals, weights = points[selected], normals[selected], weights[selected]
        paths = ()
    for path in paths:
        if not path.is_file():
            continue
        try:
            points, normals, weights = _read_ply(path) if path.suffix == ".ply" else _read_sparse(path)
            minimum = 2000 if prefer_sparse and path == sparse else 50
            if len(points) >= minimum:
                break
        except (OSError, ValueError, IndexError, UnicodeError, OverflowError):
            warnings.append(f"{path.name} konnte nicht als Punktgeometrie gelesen werden.")
    scale_source = scene.get("scaleSource") if scale is not None else None
    if not isinstance(scale_source, str):
        scale_source = None
    if scale is None:
        warnings.append("Maßstab unbekannt: Planmaße sind Rekonstruktionseinheiten, keine Meter.")
    up = _gravity(scene, normals, weights, warnings)
    axis_x, axis_y = _basis(up)
    origin = np.zeros(3)
    walls, projection = [], []
    if len(points) >= 50:
        lower, upper = np.percentile(points, [0.5, 99.5], axis=0)
        extent = upper - lower
        keep = np.all((points >= lower - extent * 0.1) & (points <= upper + extent * 0.1), axis=1)
        points, normals, weights = points[keep], normals[keep], weights[keep]
        axis_x, axis_y = _manhattan(points, normals, weights, up)
        if _normal_coherence(normals, weights, (axis_x, axis_y)) < 0.55:
            warnings.append("Flächenausrichtungen sind schwach bestimmt; Wandkandidaten beruhen auf Punktdichte und Höhenabdeckung.")
        basis = np.column_stack([axis_x, axis_y, up])
        coordinates = points @ basis
        centre = np.median(coordinates, axis=0)
        centre[2] = np.percentile(coordinates[:, 2], 3)
        origin = basis @ centre
        xyh = coordinates - centre
        walls = _wall_segments(xyh, normals, weights, (axis_x, axis_y))
        width = float(np.max(np.ptp(np.percentile(xyh[:, :2], [1, 99], axis=0), axis=0)))
        if width > 1e-8:
            # Keep the outline and vertical furniture visible instead of
            # plotting an even carpet of floor and ceiling returns.
            if lidar:
                vertical = vertical_surfaces(normals, up)
                if vertical.sum() >= 50:
                    xyh = xyh[vertical]
            cells = np.floor(xyh[:, :2] / (width / 260)).astype(np.int64)
            _, indices = np.unique(cells, axis=0, return_index=True)
            if len(indices) > MAX_PLAN_POINTS:
                indices = indices[np.linspace(0, len(indices) - 1, MAX_PLAN_POINTS).astype(int)]
            projection = xyh[indices, :2].tolist()
    if not walls:
        warnings.append("Keine ausreichend zusammenhängenden vertikalen Wandflächen erkannt; nur Punktprojektion verfügbar.")
    if len(points) < 50:
        warnings.append("Zu wenig rekonstruierte Punktgeometrie für einen belastbaren Grundriss.")
    cameras = []
    for index, camera in enumerate(scene.get("cameras", [])):
        if not isinstance(camera, dict):
            continue
        try:
            position = np.asarray(camera.get("position"), dtype=float)
            target = np.asarray(camera.get("target"), dtype=float)
        except (TypeError, ValueError):
            continue
        if position.shape != (3,) or not np.isfinite(position).all():
            continue
        relative = position - origin
        direction = target - position if target.shape == (3,) and np.isfinite(target).all() else np.zeros(3)
        projected = np.array([direction @ axis_x, direction @ axis_y])
        length = np.linalg.norm(projected)
        if length > 1e-8:
            projected /= length
        view = {"position": [float(relative @ axis_x), float(relative @ axis_y)],
                "direction": projected.tolist(), "index": index}
        if lidar:
            view["vertical"] = float(direction @ up) / max(float(np.linalg.norm(direction)), 1e-8)
        cameras.append(view)
    return {"version": 1, "origin": origin.tolist(), "axisX": axis_x.tolist(), "axisY": axis_y.tolist(),
            "up": up.tolist(), "metersPerUnit": scale, "scaleSource": scale_source,
            "walls": walls, "points": projection, "cameras": cameras, "warnings": warnings}
