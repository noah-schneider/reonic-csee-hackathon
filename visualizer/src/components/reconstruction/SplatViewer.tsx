import { useEffect, useLayoutEffect, useRef, useState } from 'react'
import { AlertCircle, Focus, LoaderCircle, Maximize, Minimize, Move3D, Orbit, Pause, Play, RotateCcw, Ruler } from 'lucide-react'
import * as THREE from 'three'
import { OrbitControls } from 'three/addons/controls/OrbitControls.js'
import { SparkRenderer, SplatMesh } from '@sparkjsdev/spark'
import type { ReconstructionJob } from '@/lib/reconstruction'
import { MeasurementOverlay, pickSplatSurface } from './splatMeasurement'
import type { MeasurePoint, MeasureSegment } from './splatMeasurement'
import { pickMeasuredPoint, readSurface } from './lidarMeasurement'

type Mode = 'orbit' | 'fly'

type CaptureCamera = NonNullable<ReconstructionJob['view']> & { name?: string }

type SplatViewerProps = {
  url: string
  fileName: string
  sceneUrl?: string
  surfaceUrl?: string
  lidar?: boolean
  view?: ReconstructionJob['view']
  visible?: boolean
  measurementMode?: boolean
  measurementPoints?: MeasurePoint[]
  measurements?: MeasureSegment[]
  metersPerUnit?: number | null
  onMeasurePoint?: (point: MeasurePoint) => void
  onMeasurementModeChange?: (active: boolean) => void
  cameraRequest?: { index: number; requestId: number }
  onCameraChange?: (index: number) => void
}

export default function SplatViewer({ url, fileName, sceneUrl, surfaceUrl, lidar, view, visible = true, measurementMode = false, measurementPoints = [], measurements = [], metersPerUnit, onMeasurePoint, onMeasurementModeChange, cameraRequest, onCameraChange }: SplatViewerProps) {
  const hostRef = useRef<HTMLDivElement>(null)
  const overlayRef = useRef<HTMLDivElement>(null)
  const frameRef = useRef<HTMLDivElement>(null)
  const modeRef = useRef<Mode>('orbit')
  const resetRef = useRef<() => void>(() => {})
  const modeChangeRef = useRef<(mode: Mode) => void>(() => {})
  const cameraChangeRef = useRef<(index: number) => void>(() => {})
  const tourToggleRef = useRef<() => void>(() => {})
  const measurementSyncRef = useRef<() => void>(() => {})
  const interactionRef = useRef({ visible, measurementMode, measurementPoints, measurements, metersPerUnit, onMeasurePoint, onCameraChange, cameraRequest })
  useLayoutEffect(() => {
    interactionRef.current = { visible, measurementMode, measurementPoints, measurements, metersPerUnit, onMeasurePoint, onCameraChange, cameraRequest }
  }, [visible, measurementMode, measurementPoints, measurements, metersPerUnit, onMeasurePoint, onCameraChange, cameraRequest])
  const [expanded, setExpanded] = useState(false)
  const toggleFullscreen = () => {
    const frame = frameRef.current
    if (!frame) return
    if (expanded) {
      if (document.fullscreenElement === frame) void document.exitFullscreen().catch(() => {})
      setExpanded(false)
      return
    }
    // Some mobile and embedded browsers disallow the Fullscreen API.
    // Always provide an in-page alternative with an explicit close action.
    setExpanded(true)
    if (document.fullscreenEnabled) void frame.requestFullscreen().catch(() => {})
  }
  useEffect(() => {
    if (!expanded) return
    const previous = document.body.style.overflow
    document.body.style.overflow = 'hidden'
    const onKey = (event: KeyboardEvent) => {
      if (event.key === 'Escape' && !document.fullscreenElement) setExpanded(false)
    }
    const sync = () => { if (!document.fullscreenElement) setExpanded(false) }
    document.addEventListener('keydown', onKey)
    document.addEventListener('fullscreenchange', sync)
    return () => {
      document.body.style.overflow = previous
      document.removeEventListener('keydown', onKey)
      document.removeEventListener('fullscreenchange', sync)
    }
  }, [expanded])
  const [mode, setMode] = useState<Mode>('orbit')
  const [loading, setLoading] = useState(true)
  const [loadedPercent, setLoadedPercent] = useState<number | null>(null)
  const [error, setError] = useState<string>()
  const [splatCount, setSplatCount] = useState<number>()
  const [cameraCount, setCameraCount] = useState(0)
  const [cameraIndex, setCameraIndex] = useState(0)
  const [tourPlaying, setTourPlaying] = useState(false)
  const [retryKey, setRetryKey] = useState(0)
  const [loadPhase, setLoadPhase] = useState('Die Ansicht wird vorbereitet.')
  const [picking, setPicking] = useState(false)
  const [measurementMessage, setMeasurementMessage] = useState('')
  const poseKey = JSON.stringify(view ?? null)
  const measurementKey = JSON.stringify([measurementPoints, measurements, metersPerUnit])

  useEffect(() => { measurementSyncRef.current() }, [measurementKey])
  useEffect(() => {
    if (cameraRequest) cameraChangeRef.current(cameraRequest.index)
  }, [cameraRequest])

  useEffect(() => {
    const host = hostRef.current
    if (!host) return
    let disposed = false
    const abort = new AbortController()
    let release = () => {}
    const initialize = () => {
    let renderer: THREE.WebGLRenderer
    setLoading(true)
    setError(undefined)
    setLoadedPercent(null)
    setSplatCount(undefined)
    setCameraCount(0)
    setTourPlaying(false)
    setPicking(false)
    setMeasurementMessage('')
    setLoadPhase('Die Ansicht wird vorbereitet.')
    try {
      renderer = new THREE.WebGLRenderer({ antialias: false, alpha: false, powerPreference: 'high-performance' })
    } catch {
      setLoading(false)
      setError('Die 3D-Ansicht benötigt WebGL 2. Aktiviere die Grafikbeschleunigung im Browser. Das Modell kannst du weiterhin herunterladen.')
      return
    }
    const scene = new THREE.Scene()
    // Match gsplat's black background. Dark surfaces can have low opacity.
    scene.background = new THREE.Color(0x000000)
    const camera = new THREE.PerspectiveCamera(60, 1, 0.01, 10000)
    const canvas = renderer.domElement
    canvas.tabIndex = 0
    canvas.setAttribute('aria-label', 'Interaktives 3D-Modell. Ziehen zum Drehen, Mausrad zum Zoomen. Im Erkunden-Modus mit W A S D bewegen, Q und E für die Höhe.')
    host.appendChild(canvas)
    let orbit = new OrbitControls(camera, canvas)
    orbit.enableDamping = true
    orbit.dampingFactor = 0.09
    orbit.enabled = modeRef.current === 'orbit'
    let spark: SparkRenderer
    try {
      // The trainer uses classic rasterization (eps2d 0.3) and sorts by camera depth.
      spark = new SparkRenderer({
        renderer, sortRadial: false, preBlurAmount: 0.3, blurAmount: 0,
        maxStdDev: 3.33, accumExtSplats: true,
      })
    } catch (reason) {
      orbit.dispose()
      renderer.dispose()
      canvas.remove()
      setLoading(false)
      setError(reason instanceof Error ? reason.message : 'Die 3D-Ansicht konnte nicht initialisiert werden.')
      return
    }
    scene.add(spark)
    const overlay = overlayRef.current ? new MeasurementOverlay(scene, overlayRef.current) : undefined
    measurementSyncRef.current = () => {
      const current = interactionRef.current
      overlay?.set(current.measurementPoints, current.measurements, current.metersPerUnit)
    }
    measurementSyncRef.current()
    let splats: SplatMesh | undefined
    let readyToRender = false
    const startPosition = new THREE.Vector3(3, 2, 3)
    const startTarget = new THREE.Vector3()
    const startUp = new THREE.Vector3(0, 1, 0)
    let movementSpeed = 1
    let startFov = 60
    let captureFov = startFov
    const applyFov = (fov: number) => {
      captureFov = fov
      // Portrait screens otherwise crop the room down to a narrow strip.
      // Bound the extra angle to avoid showing unobserved areas far outside
      // the original view, especially in the full-screen phone layout.
      const factor = lidar ? Math.min(1.48, Math.max(1, 1 / camera.aspect)) : 1
      camera.fov = Math.max(fov, Math.min(77, THREE.MathUtils.radToDeg(
        2 * Math.atan(Math.tan(THREE.MathUtils.degToRad(fov) / 2) * factor),
      )))
    }
    let tourActive = false
    let advanceTour: (delta: number) => void = () => {}
    const resetOrbit = (target: THREE.Vector3) => {
      // OrbitControls caches the camera's up axis when it is constructed.
      // Recreate it when choosing a recovered camera with a different up vector.
      orbit.dispose()
      orbit = new OrbitControls(camera, canvas)
      orbit.enableDamping = true
      orbit.dampingFactor = 0.09
      orbit.enabled = modeRef.current === 'orbit'
      orbit.target.copy(target)
      orbit.update()
    }
    const stopTour = () => {
      if (!tourActive) return
      tourActive = false
      setTourPlaying(false)
      const direction = camera.getWorldDirection(new THREE.Vector3())
      resetOrbit(camera.position.clone().addScaledVector(direction, Math.max(movementSpeed * 2, 0.1)))
    }
    const reset = () => {
      stopTour()
      camera.position.copy(startPosition)
      camera.up.copy(startUp)
      applyFov(startFov)
      camera.updateProjectionMatrix()
      camera.lookAt(startTarget)
      resetOrbit(startTarget)
    }
    resetRef.current = reset
    modeChangeRef.current = (next) => {
      stopTour()
      orbit.enabled = next === 'orbit'
      if (next === 'orbit') {
        const direction = camera.getWorldDirection(new THREE.Vector3())
        orbit.target.copy(camera.position).addScaledVector(direction, Math.max(camera.position.distanceTo(startTarget), movementSpeed * 2))
        orbit.update()
      }
      canvas.focus({ preventScroll: true })
    }
    let measured: Float32Array | undefined
    let surfaceFailed = false
    if (surfaceUrl) {
      void fetch(surfaceUrl, { signal: AbortSignal.any([abort.signal, AbortSignal.timeout(30000)]) })
        .then(async response => {
          if (!response.ok) throw new Error('LiDAR')
          measured = readSurface(await response.arrayBuffer())
        })
        .catch(() => { surfaceFailed = true })
    }
    const sceneRequest = sceneUrl ? fetch(sceneUrl, { signal: AbortSignal.any([abort.signal, AbortSignal.timeout(12000)]) }).then(async (response) => response.ok ? await response.json() as { view?: CaptureCamera; cameras?: CaptureCamera[] } : null).catch(() => null) : Promise.resolve(null)
    const loadModel = async () => {
      // Own the fetch so switching jobs cancels the large download. Closing the
      // wrapper on abort lets Spark's decoder finish instead of awaiting chunks.
      setLoadPhase('3D-Modell wird übertragen …')
      const response = await fetch(url, { signal: AbortSignal.any([abort.signal, AbortSignal.timeout(180000)]) })
      if (!response.ok || !response.body) throw new Error(`Modelldatei nicht erreichbar (HTTP ${response.status}).`)
      const total = Number(response.headers.get('content-length')) || 0
      const reader = response.body.getReader()
      let transferError: unknown
      let loaded = 0
      let lastPercent = -1
      const stream = new ReadableStream<Uint8Array>({
        async pull(controller) {
          try {
            const chunk = await reader.read()
            if (chunk.done) { controller.close(); if (!disposed) setLoadPhase('Übertragung abgeschlossen. 3D-Daten werden vorbereitet …'); return }
            loaded += chunk.value.byteLength
            const percent = total ? Math.min(100, Math.round(loaded / total * 100)) : null
            if (!disposed && percent !== lastPercent) { setLoadedPercent(percent); lastPercent = percent ?? -1 }
            controller.enqueue(chunk.value)
          } catch (reason) {
            transferError = reason
            controller.close()
          }
        },
        cancel() { return reader.cancel().catch(() => {}) },
      })
      if (disposed) { await reader.cancel().catch(() => {}); return undefined }
      const model = new SplatMesh({ stream, streamLength: total || undefined, fileName, extSplats: true, minRaycastOpacity: 0.09 })
      splats = model
      scene.add(model)
      await model.initialized
      if (transferError) throw transferError
      if (total && !response.headers.get('content-encoding') && loaded !== total) {
        throw new Error('Das 3D-Modell wurde unvollständig übertragen.')
      }
      return model
    }
    void Promise.all([loadModel(), sceneRequest]).then(([model, metadata]) => {
      if (disposed || !model) return
      splats = model
      // Retain original scene camera indices, shared with the floor-plan view.
      const cameras = metadata?.cameras ?? []
      const validCamera = (item: CaptureCamera) => item.position?.length === 3 && item.target?.length === 3 && [...item.position, ...item.target].every(Number.isFinite)
      const validCameras = cameras.filter(validCamera)
      // Camera metadata avoids an O(splat count) main-thread scan on large PLYs.
      const cameraBounds = validCameras.length > 1 ? new THREE.Box3().setFromPoints(validCameras.map((item) => new THREE.Vector3().fromArray(item.position))) : undefined
      const bounds = cameraBounds || splats.getBoundingBox()
      const center = bounds.getCenter(new THREE.Vector3())
      const size = bounds.getSize(new THREE.Vector3()).length()
      const pathSize = cameraBounds ? size : 0
      const radius = Math.max((pathSize > 0.01 ? pathSize : size) * 0.5, 0.1)
      movementSpeed = Math.max(radius * 0.15, 0.05)
      const initialView: ReconstructionJob['view'] = metadata?.view || JSON.parse(poseKey)
      if (initialView && [...initialView.position, ...initialView.target].every(Number.isFinite)) {
        startPosition.fromArray(initialView.position)
        startTarget.fromArray(initialView.target)
        if (initialView.up?.every(Number.isFinite)) startUp.fromArray(initialView.up).normalize()
        if (initialView.fov != null && initialView.fov > 1 && initialView.fov < 179) startFov = initialView.fov
      } else {
        startTarget.copy(center)
        startPosition.copy(center).add(new THREE.Vector3(radius * 1.1, radius * 0.65, radius * 1.1))
      }
      camera.near = Math.max(radius / 10000, 0.001)
      camera.far = Math.max(radius * 100, size * 2, 100)
      camera.updateProjectionMatrix()
      reset()
      if (validCameras.length) {
        const closest = cameras.reduce((best, item, index) => validCamera(item) && new THREE.Vector3().fromArray(item.position).distanceToSquared(startPosition) < new THREE.Vector3().fromArray(cameras[best].position).distanceToSquared(startPosition) ? index : best, cameras.findIndex(validCamera))
        setCameraCount(cameras.length)
        setCameraIndex(closest)
        let currentIndex = closest
        let tourPosition = closest
        const poseCamera = new THREE.PerspectiveCamera()
        const poses = cameras.map((item) => {
          if (!validCamera(item)) return null
          poseCamera.position.fromArray(item.position)
          poseCamera.up.fromArray(item.up || [0, 1, 0]).normalize()
          poseCamera.lookAt(new THREE.Vector3().fromArray(item.target))
          return { position: poseCamera.position.clone(), rotation: poseCamera.quaternion.clone(), fov: item.fov || startFov }
        })
        const steps = poses.slice(1).flatMap((pose, index) => pose && poses[index] ? [pose.position.distanceTo(poses[index]!.position)] : []).filter((step) => step > 1e-6).sort((a, b) => a - b)
        const jumpLimit = Math.max((steps[Math.floor(steps.length / 2)] || 0) * 8, radius * 0.08, 1e-5)
        const reportIndex = (index: number) => {
          if (currentIndex === index) return
          currentIndex = index
          setCameraIndex(index)
          interactionRef.current.onCameraChange?.(index)
        }
        cameraChangeRef.current = (index) => {
          stopTour()
          const item = cameras[index]
          if (!item || !validCamera(item)) return
          camera.position.fromArray(item.position)
          camera.up.fromArray(item.up || [0, 1, 0]).normalize()
          if (item.fov != null && item.fov > 1 && item.fov < 179) applyFov(item.fov)
          camera.lookAt(new THREE.Vector3().fromArray(item.target))
          camera.updateProjectionMatrix()
          resetOrbit(new THREE.Vector3().fromArray(item.target))
          setCameraIndex(index)
          currentIndex = index
          tourPosition = index
          interactionRef.current.onCameraChange?.(index)
        }
        tourToggleRef.current = () => {
          if (tourActive) { stopTour(); return }
          if (!interactionRef.current.visible || interactionRef.current.measurementMode || document.hidden) return
          if (currentIndex >= cameras.length - 1) cameraChangeRef.current(0)
          tourActive = true
          orbit.enabled = false
          setTourPlaying(true)
        }
        advanceTour = (delta) => {
          tourPosition = Math.min(tourPosition + delta * 3.5, poses.length - 1)
          const index = Math.floor(tourPosition)
          const from = poses[index], to = poses[Math.min(index + 1, poses.length - 1)]
          if (!from || !to) { stopTour(); return }
          // Hold, then cut to the next registered camera across a discontinuity.
          // Never fly through unobserved space between separate camera tracks.
          const cut = from.position.distanceTo(to.position) > jumpLimit || from.rotation.angleTo(to.rotation) > Math.PI / 2
          const fraction = cut ? 0 : tourPosition - index
          camera.position.lerpVectors(from.position, to.position, fraction)
          camera.quaternion.slerpQuaternions(from.rotation, to.rotation, fraction)
          camera.up.set(0, 1, 0).applyQuaternion(camera.quaternion).normalize()
          applyFov(THREE.MathUtils.lerp(from.fov, to.fov, fraction))
          camera.updateProjectionMatrix()
          reportIndex(index)
          if (index >= poses.length - 1) stopTour()
        }
        resetRef.current = () => { reset(); currentIndex = closest; tourPosition = closest; setCameraIndex(closest); interactionRef.current.onCameraChange?.(closest) }
        const requested = interactionRef.current.cameraRequest
        if (requested) cameraChangeRef.current(requested.index)
        else interactionRef.current.onCameraChange?.(closest)
      }
      setSplatCount(splats.numSplats)
      readyToRender = true
      setLoading(false)
    }).catch((reason: unknown) => {
      if (!disposed) {
        setLoading(false)
        setError(`Das 3D-Modell konnte nicht angezeigt werden. ${reason instanceof Error ? reason.message : 'Bitte lade die Ansicht erneut.'}`)
      }
    })

    const keys = new Set<string>()
    const validKeys = new Set(['KeyW', 'KeyA', 'KeyS', 'KeyD', 'KeyQ', 'KeyE', 'ShiftLeft', 'ShiftRight'])
    let dragging = false
    let previousX = 0
    let previousY = 0
    let press: { x: number; y: number; id: number; moved: boolean } | undefined
    let pickTimer: ReturnType<typeof setTimeout> | undefined
    let pickInProgress = false
    const pointerDown = (event: PointerEvent) => {
      stopTour()
      canvas.focus({ preventScroll: true })
      if (event.button === 0) press = { x: event.clientX, y: event.clientY, id: event.pointerId, moved: false }
      if (modeRef.current !== 'fly' || event.button !== 0) return
      dragging = true
      previousX = event.clientX
      previousY = event.clientY
      canvas.setPointerCapture(event.pointerId)
    }
    const pointerMove = (event: PointerEvent) => {
      if (press && Math.hypot(event.clientX - press.x, event.clientY - press.y) > 5) press.moved = true
      if (!dragging || modeRef.current !== 'fly') return
      const yaw = new THREE.Quaternion().setFromAxisAngle(camera.up, -(event.clientX - previousX) * 0.003)
      camera.quaternion.premultiply(yaw)
      const pitch = new THREE.Quaternion().setFromAxisAngle(new THREE.Vector3(1, 0, 0), -(event.clientY - previousY) * 0.003)
      camera.quaternion.multiply(pitch)
      previousX = event.clientX
      previousY = event.clientY
    }
    const pointerUp = (event: PointerEvent) => {
      dragging = false
      const clicked = press && press.id === event.pointerId && !press.moved && event.button === 0
      press = undefined
      if (event.type === 'pointercancel' || !clicked || !readyToRender || pickInProgress || !interactionRef.current.visible || !interactionRef.current.measurementMode || !interactionRef.current.onMeasurePoint) return
      pickInProgress = true
      setPicking(true)
      setMeasurementMessage('Oberfläche wird geprüft …')
      const x = event.clientX, y = event.clientY
      // Picking is O(splat count); do it only on a deliberate click, never on hover.
      pickTimer = setTimeout(() => {
        try {
          if (disposed || !splats || !interactionRef.current.measurementMode) return
          if ((lidar || surfaceUrl) && !measured) {
            setMeasurementMessage(surfaceFailed || !surfaceUrl ? 'Die LiDAR-Daten fehlen. Lade die Ansicht erneut.' : 'Die LiDAR-Daten laden noch. Bitte gleich erneut wählen.')
            return
          }
          const visiblePoint = pickSplatSurface(splats, camera, canvas, x, y)
          const point = visiblePoint && measured ? pickMeasuredPoint(measured, camera.position, visiblePoint) : visiblePoint
          if (!point) {
            setMeasurementMessage(surfaceUrl ? 'Kein eindeutiger LiDAR-Treffer. Wähle einen Punkt auf einer geschlossenen Fläche.' : 'Hier ist die Oberfläche nicht eindeutig. Wähle eine gut erkennbare, zusammenhängende Fläche.')
            return
          }
          const previous = interactionRef.current.measurementPoints
          const nextPoint = previous.length === 1 ? 'B' : 'A'
          interactionRef.current.onMeasurePoint?.(point)
          if (nextPoint === 'B') {
            const a = new THREE.Vector3().fromArray(previous[0]).applyMatrix4(camera.matrixWorldInverse)
            const b = new THREE.Vector3().fromArray(point).applyMatrix4(camera.matrixWorldInverse)
            if (Math.abs(a.z - b.z) > .8 * a.distanceTo(b)) {
              setMeasurementMessage('Großer Tiefenunterschied. Prüfe in einer zweiten Ansicht, ob beide Punkte auf den gewünschten Flächen liegen.')
              return
            }
          }
          setMeasurementMessage(nextPoint === 'A' ? 'Punkt A gesetzt. Wähle den zweiten Punkt.' : 'Punkt B gesetzt. Die Strecke ist markiert.')
        } catch {
          if (!disposed) setMeasurementMessage('Dieser Punkt konnte nicht ermittelt werden. Bitte wähle eine andere sichtbare Fläche.')
        } finally {
          pickInProgress = false
          if (!disposed) setPicking(false)
        }
      }, 20)
    }
    const keyDown = (event: KeyboardEvent) => {
      if (validKeys.has(event.code)) stopTour()
      if (modeRef.current !== 'fly' || document.activeElement !== canvas || !validKeys.has(event.code)) return
      event.preventDefault()
      keys.add(event.code)
    }
    const keyUp = (event: KeyboardEvent) => keys.delete(event.code)
    const blur = () => { keys.clear(); dragging = false; press = undefined; stopTour() }
    const visibilityChange = () => { if (document.hidden) stopTour() }
    const contextLost = (event: Event) => {
      event.preventDefault()
      readyToRender = false
      setLoading(false)
      setError('Die Grafikverbindung wurde unterbrochen. Lade die 3D-Ansicht erneut oder lade das Modell herunter.')
    }
    canvas.addEventListener('pointerdown', pointerDown)
    canvas.addEventListener('wheel', stopTour, { passive: true })
    canvas.addEventListener('pointermove', pointerMove)
    canvas.addEventListener('pointerup', pointerUp)
    canvas.addEventListener('pointercancel', pointerUp)
    canvas.addEventListener('keydown', keyDown)
    canvas.addEventListener('blur', blur)
    canvas.addEventListener('webglcontextlost', contextLost)
    window.addEventListener('keyup', keyUp)
    window.addEventListener('blur', blur)
    document.addEventListener('visibilitychange', visibilityChange)
    const resize = () => {
      const width = Math.max(host.clientWidth, 1)
      const height = Math.max(host.clientHeight, 1)
      camera.aspect = width / height
      applyFov(captureFov)
      camera.updateProjectionMatrix()
      // Preserve fine details in smaller viewports without oversampling fullscreen.
      renderer.setPixelRatio(Math.min(2, Math.max(Math.min(window.devicePixelRatio, 1.5), 1600 / Math.max(width, height))))
      renderer.setSize(width, height)
    }
    const resizeObserver = new ResizeObserver(resize)
    resizeObserver.observe(host)
    resize()
    let previousTime = performance.now()
    const move = new THREE.Vector3()
    const right = new THREE.Vector3()
    const forward = new THREE.Vector3()
    renderer.setAnimationLoop((time) => {
      if (disposed || !readyToRender) return
      if (!interactionRef.current.visible || document.hidden) { stopTour(); previousTime = time; return }
      if (interactionRef.current.measurementMode) stopTour()
      canvas.style.cursor = interactionRef.current.measurementMode ? (pickInProgress ? 'wait' : 'crosshair') : ''
      const delta = Math.min((time - previousTime) / 1000, tourActive ? 0.25 : 0.05)
      previousTime = time
      if (tourActive) advanceTour(delta)
      else if (modeRef.current === 'orbit') orbit.update()
      else if (keys.size) {
        camera.getWorldDirection(forward)
        right.set(1, 0, 0).applyQuaternion(camera.quaternion)
        move.set(0, 0, 0)
        if (keys.has('KeyW')) move.add(forward)
        if (keys.has('KeyS')) move.sub(forward)
        if (keys.has('KeyD')) move.add(right)
        if (keys.has('KeyA')) move.sub(right)
        if (keys.has('KeyE')) move.add(camera.up)
        if (keys.has('KeyQ')) move.sub(camera.up)
        const boost = keys.has('ShiftLeft') || keys.has('ShiftRight') ? 3 : 1
        camera.position.addScaledVector(move.normalize(), movementSpeed * boost * delta)
      }
      camera.updateMatrixWorld(true)
      overlay?.update(camera, host.clientWidth, host.clientHeight)
      try { renderer.render(scene, camera) } catch (reason) {
        renderer.setAnimationLoop(null)
        setError(reason instanceof Error ? reason.message : 'Die 3D-Ansicht konnte nicht gerendert werden.')
      }
    })
    return () => {
      disposed = true
      renderer.setAnimationLoop(null)
      if (pickTimer) clearTimeout(pickTimer)
      resizeObserver.disconnect()
      canvas.removeEventListener('pointerdown', pointerDown)
      canvas.removeEventListener('wheel', stopTour)
      canvas.removeEventListener('pointermove', pointerMove)
      canvas.removeEventListener('pointerup', pointerUp)
      canvas.removeEventListener('pointercancel', pointerUp)
      canvas.removeEventListener('keydown', keyDown)
      canvas.removeEventListener('blur', blur)
      canvas.removeEventListener('webglcontextlost', contextLost)
      window.removeEventListener('keyup', keyUp)
      window.removeEventListener('blur', blur)
      document.removeEventListener('visibilitychange', visibilityChange)
      orbit.dispose()
      overlay?.dispose()
      const model = splats
      if (model?.isInitialized) model.dispose()
      else if (model) void model.initialized.then(() => model.dispose(), () => model.dispose())
      spark.dispose()
      renderer.dispose()
      canvas.remove()
      resetRef.current = () => {}
      modeChangeRef.current = () => {}
      cameraChangeRef.current = () => {}
      tourToggleRef.current = () => {}
      measurementSyncRef.current = () => {}
    }
    }
    // StrictMode cleans up its probe before this microtask. The probe must not
    // start a second large download, decoder, or WebGL context.
    queueMicrotask(() => { if (!disposed) release = initialize() || (() => {}) })
    return () => { disposed = true; abort.abort(); release() }
  }, [url, fileName, sceneUrl, surfaceUrl, lidar, poseKey, retryKey])

  const changeMode = (next: Mode) => {
    if (modeRef.current === next) { modeChangeRef.current(next); return }
    modeRef.current = next
    setMode(next)
    modeChangeRef.current(next)
  }
  return (
    <div className={expanded ? "splat-viewer is-expanded" : "splat-viewer"} ref={frameRef}>
      <div className="splat-canvas" ref={hostRef} />
      <div ref={overlayRef} aria-hidden="true" style={{ position: 'absolute', inset: 0, pointerEvents: 'none', overflow: 'hidden' }} />
      <div className="viewer-topline"><span><Focus size={14} />3D-Ansicht</span>{splatCount != null && <span>{splatCount.toLocaleString('de-DE')} Splats</span>}</div>
      {loading && !error && <div className="viewer-message"><LoaderCircle className="spin" size={28} /><strong>3D-Modell laden</strong><span>{loadPhase}{loadedPercent != null && loadedPercent < 100 ? ` ${loadedPercent} %` : ''}</span><span>Große Modelle können etwas Zeit benötigen. Du kannst währenddessen eine andere Aufnahme auswählen.</span></div>}
      {error && <div className="viewer-message viewer-error" role="alert"><AlertCircle size={28} /><strong>Ansicht nicht verfügbar</strong><span>{error}</span><button className="secondary-button" type="button" onClick={() => setRetryKey((key) => key + 1)}><RotateCcw size={15} />Ansicht erneut laden</button></div>}
      {!loading && !error && <>
        {measurementMode && <div role="status" aria-live="polite" style={{ position: 'absolute', top: cameraCount > 1 ? 160 : 62, left: 18, right: 18, pointerEvents: 'none', display: 'flex', justifyContent: 'center' }}><span style={{ display: 'inline-flex', gap: 7, alignItems: 'center', maxWidth: 480, padding: '9px 12px', borderRadius: 9, background: '#fffffff5', color: '#071b71', fontSize: 11, lineHeight: 1.5, boxShadow: '0 2px 12px #00000033' }}>{picking ? <LoaderCircle className="spin" size={16} style={{ flexShrink: 0 }} /> : <Ruler size={16} style={{ flexShrink: 0 }} />}{measurementMessage || (measurementPoints.length === 1 ? 'Punkt B auf einer sichtbaren Oberfläche wählen.' : lidar ? 'Zwei LiDAR-Punkte auf sichtbaren Flächen wählen.' : 'Zwei Punkte auf sichtbaren Oberflächen anklicken. Ziehen bewegt die Ansicht.')}</span></div>}
        {cameraCount > 1 && <div className="capture-camera-control"><label htmlFor="capture-camera"><CameraIcon />Aufnahmeposition <strong>{cameraIndex + 1} / {cameraCount}</strong></label><input id="capture-camera" type="range" min={0} max={cameraCount - 1} value={cameraIndex} onChange={(event) => cameraChangeRef.current(Number(event.target.value))} aria-label="Entlang der aufgenommenen Kamerapositionen navigieren" /><button type="button" disabled={measurementMode} aria-pressed={tourPlaying} onClick={() => tourToggleRef.current()} title={measurementMode ? 'Zum Starten des Rundgangs den Messmodus beenden' : 'Rundgang entlang der aufgenommenen Kamerapositionen'} style={{ display: 'flex', alignItems: 'center', justifyContent: 'center', gap: 6, width: '100%', marginTop: 9, padding: '7px 10px', border: '1px solid #dbe5f6', borderRadius: 7, background: tourPlaying ? '#071b71' : '#f0f5ff', color: tourPlaying ? '#fff' : '#071b71', fontSize: 11, fontWeight: 600, cursor: measurementMode ? 'not-allowed' : 'pointer', opacity: measurementMode ? 0.55 : 1 }}>{tourPlaying ? <Pause size={13} /> : <Play size={13} />}{tourPlaying ? 'Rundgang pausieren' : 'Rundgang starten'}</button></div>}
        <div className="viewer-toolbar" aria-label="3D-Steuerung">
          <button type="button" className={mode === 'orbit' ? 'selected' : ''} aria-pressed={mode === 'orbit'} onClick={() => changeMode('orbit')}><Orbit size={17} />Umkreisen</button>
          <button type="button" className={mode === 'fly' ? 'selected' : ''} aria-pressed={mode === 'fly'} onClick={() => changeMode('fly')}><Move3D size={17} />Erkunden</button>
          {onMeasurementModeChange && <button type="button" className={measurementMode ? 'selected' : ''} aria-pressed={measurementMode} onClick={() => { setMeasurementMessage(''); onMeasurementModeChange(!measurementMode) }}><Ruler size={17} />Messen</button>}
          <span />
          <button type="button" title="Aufnahmeansicht wiederherstellen" aria-label="Ansicht zurücksetzen" onClick={() => resetRef.current()}><RotateCcw size={17} /></button>
          <button type="button" aria-label={expanded ? 'Vollbild schließen' : 'Vollbild'} title={expanded ? 'Vollbild schließen' : 'Vollbild'} onClick={toggleFullscreen}>{expanded ? <Minimize size={17} /> : <Maximize size={17} />}</button>
        </div>
        <p className="viewer-help">{measurementMode ? (lidar ? 'Auf LiDAR-Fläche tippen · Zum Bewegen ziehen' : 'Messpunkt setzen · Zum Bewegen ziehen') : mode === 'orbit' ? 'Zum Drehen ziehen · Rechts ziehen zum Verschieben · Scrollen zum Zoomen' : 'WASD zum Bewegen · Q und E für die Höhe · Ziehen zum Umsehen'}</p>
      </>}
    </div>
  )
}

function CameraIcon() { return <Focus size={14} /> }
