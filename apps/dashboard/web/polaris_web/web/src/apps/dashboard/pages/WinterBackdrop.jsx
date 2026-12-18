import { useEffect, useRef } from 'react'

function createFlakeSprite(color) {
    const sprite = document.createElement('canvas')
    sprite.width = 24
    sprite.height = 24
    const context = sprite.getContext('2d')
    const glow = context.createRadialGradient(12, 12, 0, 12, 12, 12)
    glow.addColorStop(0, `rgba(${color}, 1)`)
    glow.addColorStop(0.44, `rgba(${color}, 0.9)`)
    glow.addColorStop(1, `rgba(${color}, 0)`)
    context.fillStyle = glow
    context.fillRect(0, 0, 24, 24)
    return sprite
}

export default function WinterBackdrop() {
    const canvasRef = useRef(null)

    useEffect(() => {
        const canvas = canvasRef.current
        const context = canvas?.getContext('2d')
        if (!context) return

        const reducedMotion = window.matchMedia('(prefers-reduced-motion: reduce)')
        const whiteFlake = createFlakeSprite('255, 255, 255')
        const paleFlake = createFlakeSprite('143, 117, 196')
        let flakes = []
        let width = 0
        let height = 0
        let frame = 0
        let lastTime = 0
        let elapsed = 0

        function paint(time) {
            const delta = lastTime ? Math.min((time - lastTime) / 1000, 0.05) : 0
            lastTime = time
            elapsed += delta
            context.clearRect(0, 0, width, height)

            for (const flake of flakes) {
                const y = (flake.y + elapsed * flake.speed) % (height + 32) - 16
                const sway = Math.sin(elapsed * flake.frequency + flake.phase) * flake.sway
                const x = (flake.x + elapsed * flake.wind + sway + width + 64) % (width + 64) - 32
                const diameter = flake.radius * 2
                context.globalAlpha = flake.opacity
                context.drawImage(flake.sprite, x - flake.radius, y - flake.radius, diameter, diameter)
            }

            if (!reducedMotion.matches) frame = window.requestAnimationFrame(paint)
        }

        function refresh() {
            window.cancelAnimationFrame(frame)
            lastTime = 0
            paint(performance.now())
        }

        function resize() {
            width = canvas.clientWidth
            height = canvas.clientHeight
            if (!width || !height) return

            const scale = Math.min(window.devicePixelRatio || 1, 2)
            canvas.width = Math.round(width * scale)
            canvas.height = Math.round(height * scale)
            context.setTransform(scale, 0, 0, scale, 0, 0)

            const count = Math.min(240, Math.round(width * height / 6900))
            flakes = Array.from({ length: count }, (_, index) => {
                const depth = Math.random()
                const tinted = index % 2 === 0
                return {
                    x: Math.random() * (width + 64),
                    y: Math.random() * (height + 32),
                    radius: 1.3 + depth * depth * 2.6,
                    speed: 11 + depth * depth * 47,
                    frequency: 0.65 + Math.random() * 0.85,
                    phase: Math.random() * Math.PI * 2,
                    sway: 2 + depth * 9,
                    wind: 3 + depth * 8,
                    opacity: tinted ? 0.25 + depth * 0.24 : 0.58 + depth * 0.4,
                    sprite: tinted ? paleFlake : whiteFlake,
                }
            })
            refresh()
        }

        // The backdrop is fixed to the viewport. Observe its size so printing and hidden
        // layouts do not leave an old frame buffer running.
        const observer = new ResizeObserver(() => {
            window.cancelAnimationFrame(frame)
            resize()
        })
        observer.observe(canvas)
        reducedMotion.addEventListener('change', refresh)
        resize()

        return () => {
            window.cancelAnimationFrame(frame)
            observer.disconnect()
            reducedMotion.removeEventListener('change', refresh)
        }
    }, [])

    return (
        <div className="winter-backdrop" aria-hidden="true">
            <div className="winter-scene" />
            <canvas className="winter-backdrop__snow" ref={canvasRef} />
        </div>
    )
}
