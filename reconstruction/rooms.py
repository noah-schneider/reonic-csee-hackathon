"""Estimate rectangular room spans where four observed wall lines support them.

Room bounds are hypotheses. They never add missing wall geometry to the plan.
"""
from itertools import combinations
from pathlib import Path

import numpy as np


def wall_lines(plan, axis, merge):
    """Group collinear segments and nearby parallel faces of one wall."""
    pieces = []
    for wall in plan["walls"]:
        a, b = wall["a"], wall["b"]
        if abs(a[axis] - b[axis]) > merge * .1:
            continue
        low, high = sorted((a[1-axis], b[1-axis]))
        if high-low > merge:
            pieces.append(((a[axis]+b[axis])*.5, low, high))
    lines = []
    for piece in sorted(pieces):
        if not lines or piece[0] - lines[-1][0][0] > merge:
            lines.append([])
        lines[-1].append(piece)
    # Bound combinatorics in cluttered scans.
    return sorted(sorted(lines, key=lambda group: sum(b-a for _, a, b in group), reverse=True)[:12])


def coverage(line, low, high):
    intervals = sorted((max(a, low), min(b, high)) for _, a, b in line if b > low and a < high)
    end, length = low, 0
    for start, stop in intervals:
        length += max(0, stop-max(start, end))
        end = max(stop, end)
    return length / (high-low)


def ceiling_support(lines, axis, points, merge):
    """Use upper-wall evidence for room hypotheses only. Never close gaps on the plan."""
    def bins(samples):
        occupied, count = np.unique(np.floor(samples / merge), return_counts=True)
        return occupied[count >= 3]

    low, high = np.percentile(points[:, 2], [1, 99])
    if high - low <= merge:
        return lines
    kept = []
    for line in lines:
        extended = list(line)
        for pos in sorted(set(entry[0] for entry in line)):
            strip = points[np.abs(points[:, axis] - pos) <= .17 * merge]
            z = (strip[:, 2] - low) / (high - low)
            upper = strip[(z >= .84) & (z <= 1), 1-axis]
            # A cabinet often has strong vertical evidence at waist height but
            # very little near the ceiling compared with other parallel walls.
            if len(upper) < max(12, .04 * len(strip)):
                continue
            middle = strip[(z > .3) & (z < .8), 1-axis]
            support = np.intersect1d(bins(upper), bins(middle))
            if len(support) >= 3:
                # Only support an observed wall line, never create a new axis.
                extended.extend((pos, i*merge, (i+1)*merge) for i in support)
        if len(extended) > len(line):
            kept.append(sorted(extended))
    # Do not discard the original evidence when the ceiling is out of shot.
    return kept if len(kept) >= 2 else lines


def wall_merge_distance(plan):
    scale = plan.get("metersPerUnit")
    if scale:
        return .30 / scale
    corners = [w[key] for w in plan["walls"] for key in ("a", "b")]
    return max(np.ptp(corners, axis=0)) * .032


def rectangles(plan, points=None):
    """Rank room candidates by wall coverage and camera support. Reject through-walls."""
    cams = np.asarray([c["position"] for c in plan["cameras"]], float)
    if len(cams) < 3 or len(plan["walls"]) < 4:
        return []
    merge = wall_merge_distance(plan)
    if merge < 1e-8:
        return []
    lines = [wall_lines(plan, axis, merge) for axis in (0, 1)]
    if points is not None and len(points) >= 2000:
        lines = [ceiling_support(lines[axis], axis, points, merge) for axis in (0, 1)]
    candidates = []
    for i, j in combinations(range(len(lines[0])), 2):
        for k, l in combinations(range(len(lines[1])), 2):
            low = [lines[0][i][-1][0], lines[1][k][-1][0]]
            high = [lines[0][j][0][0], lines[1][l][0][0]]
            size = np.subtract(high, low)
            if min(size) < 4*merge or min(size) < max(size)*.21:
                continue
            support = [coverage(lines[axis][line], low[1-axis], high[1-axis])
                       for axis, pair in enumerate(((i, j), (k, l))) for line in pair]
            if min(support) < .24 or sum(support) < 2.25:
                continue
            if any(coverage(line, low[1-axis], high[1-axis]) >= .54
                   for axis, (a, b) in enumerate(((i, j), (k, l))) for line in lines[axis][a+1:b]):
                continue
            inside = np.all((cams > low + .08*size) & (cams < high - .08*size), axis=1)
            if inside.sum() < 3 or np.linalg.norm(np.ptp(cams[inside], axis=0)) < .12 * min(size):
                continue
            target = np.mean([low, high], axis=0)
            # Favor a camera looking into the room, with space to see its centre.
            directions = np.array([c["direction"] for c in plan["cameras"]])
            delta = target - cams
            distance = np.linalg.norm(delta, axis=1)
            aim = (directions * delta).sum(axis=1) / np.maximum(distance, 1e-8)
            # A downward or upward shot may point at the centre on the 2D
            # plan while showing only a floor or ceiling in the actual viewer.
            tilt = np.array([abs(c.get("vertical", -.06) + .06) for c in plan["cameras"]])
            best = int(np.argmax(np.where(inside, aim + .5 * distance / max(size) - tilt, -10)))
            candidates.append((sum(support)*np.sqrt(size.prod()), low, high,
                               plan["cameras"][best]["index"]))
    rooms = []
    for _, low, high, index in sorted(candidates, reverse=True):
        if any(np.all(np.minimum(high, room["max"]) > np.maximum(low, room["min"])) for room in rooms):
            continue
        rooms.append({"min": low, "max": high, "cameraIndex": index})
    rooms.sort(key=lambda r: tuple(r["min"]))
    for index, room in enumerate(rooms, 1):
        room["id"] = str(index)
    return rooms


def refine_faces(rooms, points, merge):
    """Resolve two sides of a partition using support in a thin strip of 3D samples."""
    for axis in (0, 1):
        for room in rooms:
            for side, sign in (("min", 1), ("max", -1)):
                pos = room[side][axis]
                other = "max" if side == "min" else "min"
                if not any(r is not room and abs(r[other][axis]-pos) < merge
                           and min(r["max"][1-axis], room["max"][1-axis]) >
                           max(r["min"][1-axis], room["min"][1-axis]) for r in rooms):
                    continue
                start, end = room["min"][1-axis], room["max"][1-axis]
                strip = points[(points[:, 1-axis] > start) & (points[:, 1-axis] < end)
                               & (np.abs(points[:, axis] - pos) <= merge)]
                if len(strip) < 150:
                    continue
                # Avoid assigning a second face without a clearly separated peak
                # supported across both wall length and height.
                offset = sign * (strip[:, axis] - pos)
                hist, edges = np.histogram(offset, bins=60, range=(-merge, merge))
                peaks = np.flatnonzero((hist > np.roll(hist, 1)) & (hist >= np.roll(hist, -1))
                                       & (hist > max(45, hist.max()*.18)))
                for peak in sorted(peaks, key=lambda i: -hist[i]):
                    centre = float((edges[peak]+edges[peak+1])/2)
                    if not .23*merge < centre < .94*merge:
                        continue
                    group = strip[np.abs(offset-centre) < merge*.041]
                    occupied = np.histogram(group[:, 1-axis], bins=10, range=(start, end))[0]
                    if ((occupied >= 4).sum() < 5
                            or np.ptp(np.percentile(group[:, 2], [5, 95])) < merge*4):
                        continue
                    room[side][axis] = float(np.median(group[:, axis]))
                    break


def infer_rooms(directory: Path, plan):
    sparse = directory / "camera-model/points3D.txt"
    coordinates = None
    lidar = (directory / "lidar.npz").is_file()
    if len(plan["walls"]) >= 4 and (lidar or sparse.is_file()):
        if lidar:
            from rgbd import measured_surfaces, vertical_surfaces
            points, normals, _ = measured_surfaces(directory)
            # Horizontal ceilings above a cabinet otherwise extend its front
            # all the way to the far wall when evaluating room hypotheses.
            points = points[vertical_surfaces(normals, plan["up"])]
        else:
            from floorplan import _read_sparse
            points = _read_sparse(sparse)[0]
        axes = np.column_stack([plan["axisX"], plan["axisY"], plan["up"]])
        coordinates = (points-plan["origin"]) @ axes
    rooms = rectangles(plan, coordinates)
    if len(rooms) > 1 and coordinates is not None:
        refine_faces(rooms, coordinates, wall_merge_distance(plan))
    return rooms
