package com.audiorouter.world

import com.audiorouter.world.ModelBuilder.Section
import kotlin.math.cos
import kotlin.math.sin

/**
 * A motorcycle with its rider, built from simple bodies: x is forward, z up, and the origin is
 * on the ground between the wheels. About 2.1 m long, like a real one.
 */
internal object BikeModel {
    const val BODY = 0
    /** Fork, handlebar, headlight: turn with the steering. */
    const val STEER = 1
    const val FRONT_WHEEL = 2
    const val REAR_WHEEL = 3
    /** The left leg on its peg (riding) or on the ground (standing): one of them shows. */
    const val LEG_UP = 4
    const val LEG_DOWN = 5
    /** Upper body, arms and head: ducks a little when it's fast. */
    const val RIDER = 6
    const val PARTS = 7

    val FRONT_AXLE = v(0.74, 0, 0.31)
    val REAR_AXLE = v(-0.70, 0, 0.32)
    /** The steering turns around this line. */
    val STEER_AT = v(0.47, 0, 0.88)
    val STEER_AXIS = v(-0.407, 0, 0.914)
    val HIP = v(-0.28, 0, 0.94)
    val HEADLIGHT = v(0.76, 0, 0.93)
    val TAILLIGHT = v(-0.95, 0, 0.90)
    const val WHEEL_RADIUS = 0.315f

    private const val BLACK = 0x17181A
    private const val DARK = 0x26282B
    private const val RUBBER = 0x121314
    private const val STEEL = 0xA9AEB4
    private const val ALU = 0x7C8187
    private const val GOLD = 0xC8973F
    private const val CLOTH = 0x3C434D
    private const val REFLECT = 0xD5D9DD

    fun build(): Model = ModelBuilder().apply {
        wheel(FRONT_AXLE, 0.31f, 0.060f, FRONT_WHEEL, discs = listOf(0.072f, -0.072f))
        wheel(REAR_AXLE, 0.32f, 0.088f, REAR_WHEEL, discs = listOf(-0.085f))
        steering()
        engine()
        body()
        rider()
    }.build()

    private fun ModelBuilder.wheel(axle: V, radius: Float, half: Float, which: Int, discs: List<Float>) {
        part = which
        look(RUBBER)
        val r = radius
        val w = half
        turned(
            axle,
            listOf(
                r - 0.098f to w * 0.70f, r - 0.080f to w * 0.92f, r - 0.055f to w, r - 0.030f to w * 0.93f, r - 0.010f to w * 0.62f, r - 0.001f to w * 0.25f,
                r - 0.001f to -w * 0.25f, r - 0.010f to -w * 0.62f, r - 0.030f to -w * 0.93f, r - 0.055f to -w, r - 0.080f to -w * 0.92f, r - 0.098f to -w * 0.70f,
            ),
            around = 40,
        )
        look(BLACK, Finish.METAL)
        val rim = r - 0.092f
        turned(axle, listOf(rim to -w * 0.74f, rim - 0.018f to -w * 0.66f, rim - 0.030f to -w * 0.3f, rim - 0.030f to w * 0.3f, rim - 0.018f to w * 0.66f, rim to w * 0.74f), around = 40)
        look(0xE0602A, Finish.PLASTIC) // a thin ring of colour on the rim
        for (s in listOf(1f, -1f)) turned(axle, listOf(rim + 0.002f to s * w * 0.755f, rim - 0.006f to s * w * 0.745f), around = 40)
        look(BLACK, Finish.METAL)
        for (k in 0 until 5) for (twin in listOf(-0.13, 0.13)) {
            val a = 2 * Math.PI * k / 5
            val from = axle + v(0.035 * cos(a), 0, 0.035 * sin(a))
            val to = axle + v((rim - 0.02) * cos(a + twin), 0, (rim - 0.02) * sin(a + twin))
            val d = to - from
            box((from + to) * 0.5f, v(d.length / 2, 0.016, 0.009), d, v(0, 1, 0).cross(d))
        }
        look(ALU, Finish.METAL)
        tube(axle + v(0, -w - 0.02, 0), axle + v(0, w + 0.02, 0), 0.030f, 12)
        for (y in discs) {
            look(STEEL, Finish.CHROME)
            turned(axle, listOf(0.150f to y, 0.105f to y), around = 36)
            turned(axle, listOf(0.105f to y - 0.004f, 0.150f to y - 0.004f), around = 36)
            look(DARK, Finish.METAL)
            turned(axle, listOf(0.107f to y, 0.050f to y * 0.8f), around = 18)
        }
        if (which == REAR_WHEEL) {
            look(ALU, Finish.METAL)
            turned(axle, listOf(0.100f to 0.10f, 0.045f to 0.10f), around = 30)
        }
    }

    private fun ModelBuilder.steering() {
        part = STEER
        bothSides = true
        look(GOLD, Finish.METAL)
        tube(v(0.60, 0.105, 0.62), v(0.452, 0.105, 0.96), 0.029f, 12)
        look(STEEL, Finish.CHROME)
        tube(v(0.735, 0.105, 0.325), v(0.60, 0.105, 0.63), 0.021f, 10)
        look(DARK, Finish.METAL)
        ellipsoid(v(0.728, 0.10, 0.335), v(0.032, 0.026, 0.055), v(1, 0, 0.4))
        box(v(0.655, 0.085, 0.36), v(0.045, 0.022, 0.032), v(0.4, 0, 1), bevel = 0.008f) // brake caliper
        // Handlebar, grips, levers, mirrors.
        look(BLACK, Finish.METAL)
        tube(listOf(v(0.47, 0, 1.03), v(0.465, 0.09, 1.035), v(0.44, 0.20, 1.085), v(0.375, 0.40, 1.075)), listOf(0.012f, 0.012f, 0.012f, 0.011f), 8, smooth = 4)
        look(RUBBER)
        tube(v(0.415, 0.275, 1.082), v(0.373, 0.405, 1.075), 0.0175f, 10)
        look(STEEL, Finish.METAL)
        tube(v(0.373, 0.405, 1.075), v(0.366, 0.425, 1.074), 0.019f, 10)
        tube(listOf(v(0.44, 0.235, 1.075), v(0.475, 0.27, 1.07), v(0.455, 0.40, 1.062)), listOf(0.007f, 0.006f, 0.005f), 6, smooth = 3)
        look(BLACK, Finish.PLASTIC)
        ellipsoid(v(0.44, 0.235, 1.09), v(0.022, 0.022, 0.018))
        tube(listOf(v(0.435, 0.235, 1.09), v(0.45, 0.30, 1.19), v(0.44, 0.375, 1.235)), listOf(0.006f, 0.006f, 0.006f), 6, smooth = 3)
        ellipsoid(v(0.447, 0.385, 1.25), v(0.020, 0.066, 0.040), v(1, -0.12, 0.05))
        look(0x8FA3B5, Finish.CHROME)
        ellipsoid(v(0.436, 0.385, 1.25), v(0.012, 0.058, 0.033), v(1, -0.12, 0.05))
        // Indicators.
        look(BLACK, Finish.PLASTIC)
        tube(v(0.58, 0.08, 0.86), v(0.60, 0.175, 0.86), 0.008f, 6)
        look(0xE8851C, Finish.PLASTIC)
        ellipsoid(v(0.605, 0.185, 0.86), v(0.028, 0.02, 0.016))
        bothSides = false
        // Triple clamps, headlight and its holder, dials, little windscreen.
        look(DARK, Finish.METAL)
        for (y in listOf(0.105, -0.105)) tube(v(0.515, y, 0.84), v(0.60, y * 0.95, 0.90), 0.011f)
        tube(v(0.553, 0, 0.72), v(0.428, 0, 1.00), 0.034f, 12)
        box(v(0.448, 0, 0.955), v(0.045, 0.135, 0.016), v(1, 0, 0.44), bevel = 0.006f)
        box(v(0.535, 0, 0.765), v(0.045, 0.135, 0.018), v(1, 0, 0.44), bevel = 0.006f)
        look(0xFFFFFF, Finish.PAINT)
        loft(
            listOf(
                Section(v(0.500, 0, 0.950), v(0, 0.060, 0), v(0, 0, 0.055), 2.6f), Section(v(0.555, 0, 0.955), v(0, 0.098, 0), v(-0.01, 0, 0.100), 2.8f),
                Section(v(0.605, 0, 0.955), v(0, 0.119, 0), v(-0.02, 0, 0.122), 2.8f),
                Section(v(0.665, 0, 0.945), v(0, 0.122, 0), v(-0.035, 0, 0.118), 2.8f), Section(v(0.725, 0, 0.93), v(0, 0.098, 0), v(-0.045, 0, 0.088), 2.8f),
            ),
            around = 24, smooth = 4,
        )
        look(BLACK, Finish.PLASTIC)
        loft(listOf(Section(v(0.715, 0, 0.93), v(0, 0.099, 0), v(-0.045, 0, 0.089), 2.8f), Section(v(0.742, 0, 0.925), v(0, 0.088, 0), v(-0.043, 0, 0.078), 2.8f)), around = 24)
        look(0xF4F8FF, Finish.HEADLIGHT)
        loft(
            listOf(
                Section(v(0.735, 0, 0.927), v(0, 0.076, 0), v(-0.038, 0, 0.066), 2.6f), Section(v(0.752, 0, 0.922), v(0, 0.062, 0), v(-0.030, 0, 0.052), 2.4f),
                Section(v(0.758, 0, 0.920), v(0, 0.030, 0), v(-0.014, 0, 0.024), 2f),
            ),
            around = 20,
        )
        look(0x20262C, Finish.GLASS)
        surface(
            List(6) { r ->
                val t = r / 5f
                List(9) { c ->
                    val s = c / 4f - 1
                    v(0.655 - 0.17 * t - 0.055 * s * s * (1 - t * 0.4), s * (0.115 - 0.03 * t * t), 1.045 + 0.20 * t - 0.028 * s * s)
                }
            },
            closed = false,
        )
        look(BLACK, Finish.PLASTIC)
        box(v(0.525, 0, 1.075), v(0.008, 0.075, 0.045), v(-0.8, 0, 0.55), bevel = 0.004f)
        look(0x3E6E8C, Finish.GLASS)
        box(v(0.515, 0, 1.081), v(0.002, 0.066, 0.037), v(-0.8, 0, 0.55))
        // Front mudguard.
        look(0xFFFFFF, Finish.PAINT)
        turned(
            FRONT_AXLE, listOf(0.322f to 0.074f, 0.338f to 0.066f, 0.347f to 0.038f, 0.350f to 0f, 0.347f to -0.038f, 0.338f to -0.066f, 0.322f to -0.074f),
            around = 18, from = 48f, to = 150f,
        )
    }

    private fun ModelBuilder.engine() {
        part = BODY
        look(0x34373B, Finish.METAL)
        box(v(0.02, 0, 0.375), v(0.215, 0.125, 0.115), v(1, 0, 0.05), bevel = 0.035f)
        look(0x55595E, Finish.METAL)
        for (k in 0 until 5) box(v(0.115 + k * 0.012, 0, 0.505 + k * 0.030), v(0.105, 0.150, 0.009), v(1, 0, -0.35), bevel = 0.004f) // cylinders with fins
        look(0x2B2D30, Finish.METAL)
        box(v(0.13, 0, 0.565), v(0.092, 0.135, 0.090), v(1, 0, -0.35), bevel = 0.02f)
        look(ALU, Finish.METAL)
        box(v(0.185, 0, 0.685), v(0.095, 0.140, 0.035), v(1, 0, -0.35), bevel = 0.02f)
        // Covers of clutch and generator.
        look(ALU, Finish.METAL)
        turned(v(-0.03, -0.128, 0.385), listOf(0.095f to 0f, 0.095f to -0.018f, 0.080f to -0.030f, 0.001f to -0.034f), around = 28)
        turned(v(0.10, 0.128, 0.375), listOf(0.001f to 0.034f, 0.074f to 0.030f, 0.088f to 0.018f, 0.088f to 0f), around = 28)
        look(DARK, Finish.METAL)
        turned(v(-0.03, -0.160, 0.385), listOf(0.045f to 0f, 0.040f to -0.006f, 0.001f to -0.007f), around = 20)
        // Radiator.
        look(0x101214, Finish.METAL)
        box(v(0.375, 0, 0.60), v(0.022, 0.150, 0.150), v(1, 0, -0.22), bevel = 0.008f)
        look(0x3A3E42, Finish.METAL)
        for (k in -4..4) box(v(0.401 + k * 0.0068, 0, 0.605 + k * 0.031), v(0.002, 0.140, 0.003), v(1, 0, -0.22))
        // Exhaust.
        look(0x8D7A66, Finish.CHROME)
        for (y in listOf(0.065, -0.065)) {
            tube(
                listOf(v(0.265, y, 0.60), v(0.345, y, 0.50), v(0.315, y * 0.9, 0.30), v(0.20, y * 0.7 - 0.02, 0.215), v(0.0, -0.06 + y * 0.3, 0.205), v(-0.20, -0.10, 0.215)),
                List(6) { 0.021f }, 10, smooth = 5,
            )
        }
        look(STEEL, Finish.METAL)
        tube(listOf(v(-0.16, -0.10, 0.215), v(-0.27, -0.135, 0.25), v(-0.36, -0.165, 0.30)), listOf(0.026f, 0.026f, 0.030f), 12, smooth = 4)
        look(0x4A4D51, Finish.METAL)
        tube(listOf(v(-0.34, -0.165, 0.290), v(-0.40, -0.172, 0.325), v(-0.70, -0.200, 0.470), v(-0.735, -0.204, 0.487)), listOf(0.034f, 0.058f, 0.062f, 0.050f), 18)
        look(0x0B0C0D)
        tube(v(-0.730, -0.2035, 0.4845), v(-0.742, -0.2047, 0.4905), 0.034f, 14)
        // Belly pan.
        look(0xFFFFFF, Finish.PAINT)
        loft(
            listOf(
                Section(v(0.33, 0, 0.265), v(0, 0.075, 0), v(0, 0, 0.050), 2.6f), Section(v(0.22, 0, 0.225), v(0, 0.135, 0), v(0, 0, 0.055), 3f),
                Section(v(0.02, 0, 0.215), v(0, 0.140, 0), v(0, 0, 0.050), 3f), Section(v(-0.14, 0, 0.225), v(0, 0.105, 0), v(0, 0, 0.030), 3f),
            ),
            around = 20, smooth = 3,
        )
    }

    private fun ModelBuilder.body() {
        part = BODY
        bothSides = true
        // Frame, swing arm, pegs.
        look(0x3B3F44, Finish.METAL)
        tube(listOf(v(0.45, 0.045, 0.87), v(0.28, 0.135, 0.795), v(0.05, 0.158, 0.70), v(-0.16, 0.140, 0.50)), List(4) { 0.0175f }, 10, smooth = 4)
        tube(listOf(v(0.475, 0.045, 0.79), v(0.30, 0.150, 0.68), v(0.05, 0.158, 0.70)), List(3) { 0.015f }, 10, smooth = 3)
        tube(v(-0.02, 0.150, 0.70), v(-0.17, 0.140, 0.50), 0.015f)
        look(DARK, Finish.METAL)
        tube(listOf(v(-0.08, 0.120, 0.70), v(-0.40, 0.095, 0.775), v(-0.80, 0.055, 0.865)), List(3) { 0.013f }, 8, smooth = 3)
        look(ALU, Finish.METAL)
        tube(listOf(v(-0.13, 0.085, 0.43), v(-0.30, 0.120, 0.415), v(-0.70, 0.132, 0.325)), listOf(0.040f, 0.036f, 0.026f), 12, smooth = 3)
        look(BLACK, Finish.METAL)
        tube(v(-0.13, 0.155, 0.375), v(-0.13, 0.255, 0.385), 0.0125f)
        tube(listOf(v(-0.18, 0.14, 0.50), v(-0.13, 0.16, 0.375)), listOf(0.012f, 0.012f), 6)
        // Panels beside the tank and under the seat.
        look(0xFFFFFF, Finish.PAINT)
        loft(
            listOf(
                Section(v(0.430, 0.120, 0.755), v(0, 0.010, 0), v(0, 0, 0.035), 2.5f), Section(v(0.360, 0.170, 0.735), v(0.02, 0.014, 0), v(0, 0, 0.100), 2.8f),
                Section(v(0.240, 0.178, 0.745), v(0, 0.014, 0), v(0, 0, 0.085), 2.8f), Section(v(0.080, 0.165, 0.765), v(0, 0.010, 0), v(0, 0, 0.030), 2.5f),
            ),
            around = 14, smooth = 3,
        )
        look(BLACK, Finish.PLASTIC)
        loft(
            listOf(
                Section(v(-0.05, 0.128, 0.735), v(0, 0.012, 0), v(0, 0, 0.055), 2.8f), Section(v(-0.20, 0.122, 0.720), v(0, 0.014, 0), v(0, 0, 0.070), 2.8f),
                Section(v(-0.38, 0.105, 0.760), v(0, 0.012, 0), v(0, 0, 0.030), 2.8f),
            ),
            around = 14, smooth = 3,
        )
        // Rear indicators.
        tube(v(-0.86, 0.04, 0.80), v(-0.88, 0.130, 0.80), 0.007f, 6)
        look(0xE8851C, Finish.PLASTIC)
        ellipsoid(v(-0.885, 0.140, 0.80), v(0.028, 0.018, 0.015))
        bothSides = false

        // Shock absorber.
        look(0xD9B32B, Finish.PLASTIC)
        for (k in 0 until 7) tube(v(-0.235 - k * 0.006, 0, 0.50 + k * 0.032), v(-0.238 - k * 0.006, 0, 0.514 + k * 0.032), 0.036f, 14)
        look(DARK, Finish.METAL)
        tube(v(-0.22, 0, 0.44), v(-0.29, 0, 0.78), 0.022f, 10)
        // Chain.
        look(0x3D3A35, Finish.METAL)
        box(v(-0.42, 0.105, 0.435), v(0.285, 0.006, 0.009), v(1, 0, 0.03))
        box(v(-0.42, 0.105, 0.305), v(0.285, 0.006, 0.009), v(1, 0, 0.14))

        // Tank.
        look(0xFFFFFF, Finish.PAINT)
        loft(
            listOf(
                Section(v(0.400, 0, 0.880), v(0, 0.060, 0), v(0, 0, 0.050), 2.4f), Section(v(0.350, 0, 0.895), v(0, 0.120, 0), v(0, 0, 0.090), 2.6f),
                Section(v(0.250, 0, 0.900), v(0, 0.163, 0), v(0, 0, 0.122), 2.6f), Section(v(0.120, 0, 0.900), v(0, 0.166, 0), v(0, 0, 0.122), 2.6f),
                Section(v(0.000, 0, 0.880), v(0, 0.132, 0), v(0, 0, 0.098), 2.5f), Section(v(-0.100, 0, 0.855), v(0, 0.098, 0), v(0, 0, 0.055), 2.4f),
            ),
            around = 28, smooth = 4,
        )
        look(DARK, Finish.METAL)
        tube(v(0.215, 0, 1.012), v(0.215, 0, 1.030), 0.032f, 16)
        look(0x15171A, Finish.PLASTIC) // a stripe along the tank
        loft(
            listOf(
                Section(v(0.345, 0, 0.980), v(0, 0.022, 0), v(0, 0, 0.008), 2.4f), Section(v(0.250, 0, 1.017), v(0, 0.030, 0), v(0, 0, 0.008), 2.4f),
                Section(v(0.110, 0, 1.017), v(0, 0.032, 0), v(0, 0, 0.008), 2.4f), Section(v(0.000, 0, 0.973), v(0, 0.030, 0), v(0, 0, 0.008), 2.4f),
            ),
            around = 10, smooth = 4,
        )
        // Seat and tail.
        look(0x1C1D20)
        loft(
            listOf(
                Section(v(-0.055, 0, 0.862), v(0, 0.085, 0), v(0, 0, 0.030), 2.5f), Section(v(-0.18, 0, 0.838), v(0, 0.125, 0), v(0, 0, 0.040), 2.7f),
                Section(v(-0.33, 0, 0.840), v(0, 0.148, 0), v(0, 0, 0.045), 2.7f), Section(v(-0.46, 0, 0.880), v(0, 0.130, 0), v(0.01, 0, 0.052), 2.7f),
                Section(v(-0.62, 0, 0.922), v(0, 0.108, 0), v(0, 0, 0.040), 2.7f), Section(v(-0.76, 0, 0.940), v(0, 0.070, 0), v(0, 0, 0.022), 2.5f),
            ),
            around = 22, smooth = 4,
        )
        look(0xFFFFFF, Finish.PAINT)
        loft(
            listOf(
                Section(v(-0.30, 0, 0.775), v(0, 0.095, 0), v(0, 0, 0.035), 2.8f), Section(v(-0.50, 0, 0.815), v(0, 0.122, 0), v(0, 0, 0.052), 2.8f),
                Section(v(-0.72, 0, 0.875), v(0, 0.102, 0), v(0, 0, 0.052), 2.8f), Section(v(-0.88, 0, 0.920), v(0, 0.066, 0), v(0, 0, 0.034), 2.6f),
                Section(v(-0.955, 0, 0.935), v(0, 0.045, 0), v(0, 0, 0.018), 2.4f),
            ),
            around = 22, smooth = 4,
        )
        look(0xE0251B, Finish.TAILLIGHT)
        box(v(-0.945, 0, 0.902), v(0.016, 0.050, 0.013), v(1, 0, -0.2), bevel = 0.005f)
        // Number plate (without a number).
        look(BLACK, Finish.PLASTIC)
        tube(listOf(v(-0.78, 0, 0.83), v(-0.88, 0, 0.76), v(-0.965, 0, 0.66)), listOf(0.022f, 0.018f, 0.014f), 8, smooth = 3, flatten = 0.5f)
        look(0xF2F2EC, Finish.PLASTIC)
        box(v(-0.985, 0, 0.625), v(0.004, 0.085, 0.060), v(1, 0, 0.35), bevel = 0.002f)
        // Rear mudguard close to the tyre.
        look(BLACK, Finish.PLASTIC)
        turned(REAR_AXLE, listOf(0.335f to 0.085f, 0.348f to 0.055f, 0.352f to 0f, 0.348f to -0.055f, 0.335f to -0.085f), around = 12, from = 60f, to = 122f)
    }

    private fun ModelBuilder.rider() {
        part = RIDER
        fun ring(x: Double, z: Double, wide: Double, deep: Double, square: Double = 2.3, tilt: Double = 0.42) =
            Section(v(x, 0, z), v(0, wide, 0), v(-deep * cos(tilt), 0, deep * sin(tilt)), square.toFloat())
        // Jacket.
        look(CLOTH)
        loft(
            listOf(
                ring(-0.335, 0.875, 0.150, 0.120, tilt = 0.2), ring(-0.315, 0.965, 0.168, 0.128, tilt = 0.25), ring(-0.265, 1.090, 0.160, 0.118),
                ring(-0.190, 1.240, 0.188, 0.134), ring(-0.110, 1.375, 0.196, 0.124), ring(-0.055, 1.455, 0.140, 0.095), ring(-0.020, 1.500, 0.078, 0.072),
            ),
            around = 26, smooth = 4,
        )
        look(0xFFFFFF, Finish.FABRIC) // coloured yoke over the shoulders
        loft(
            listOf(
                ring(-0.158, 1.295, 0.198, 0.137), ring(-0.110, 1.375, 0.203, 0.131), ring(-0.062, 1.445, 0.157, 0.104), ring(-0.032, 1.485, 0.098, 0.084),
            ),
            around = 26, smooth = 4,
        )
        look(REFLECT, Finish.PLASTIC) // reflecting stripe around the chest
        loft(listOf(ring(-0.196, 1.228, 0.1905, 0.1375), ring(-0.182, 1.254, 0.1935, 0.1385)), around = 26)
        look(0x3A3F48) // back protector
        ellipsoid(v(-0.300, 0, 1.150), v(0.035, 0.085, 0.150), v(1, 0, -0.55), v(0.5, 0, 1))
        bothSides = true
        look(CLOTH)
        tube(
            listOf(v(-0.105, 0.150, 1.400), v(-0.075, 0.215, 1.370), v(0.030, 0.305, 1.270), v(0.120, 0.365, 1.175), v(0.250, 0.350, 1.120), v(0.360, 0.335, 1.090)),
            listOf(0.070f, 0.074f, 0.062f, 0.057f, 0.048f, 0.040f), 14, smooth = 4,
        )
        look(0xFFFFFF, Finish.FABRIC)
        ellipsoid(v(-0.072, 0.208, 1.380), v(0.088, 0.082, 0.076), v(1, 0.7, -0.8))
        look(0x3A3F48)
        ellipsoid(v(0.110, 0.378, 1.172), v(0.052, 0.046, 0.050), v(1, 0.2, -0.6))
        look(0x141517)
        ellipsoid(v(0.392, 0.332, 1.085), v(0.052, 0.050, 0.038), v(1, 0, -0.15))
        tube(v(0.330, 0.338, 1.097), v(0.372, 0.334, 1.088), 0.042f, 12, 0.036f)
        bothSides = false
        // Helmet.
        look(0xF1F3F5, Finish.PLASTIC)
        ellipsoid(v(0.050, 0, 1.640), v(0.142, 0.124, 0.140), v(1, 0, 0.05), around = 26, rings = 16)
        loft( // chin
            listOf(
                Section(v(0.060, 0, 1.560), v(0, 0.112, 0), v(-0.02, 0, 0.052), 2.4f), Section(v(0.135, 0, 1.560), v(0, 0.098, 0), v(-0.012, 0, 0.044), 2.5f),
                Section(v(0.188, 0, 1.568), v(0, 0.060, 0), v(-0.008, 0, 0.032), 2.4f), Section(v(0.204, 0, 1.572), v(0, 0.030, 0), v(-0.004, 0, 0.018), 2.2f),
            ),
            around = 22, smooth = 3,
        )
        look(0xFFFFFF, Finish.PAINT) // stripes over the helmet
        ellipsoid(v(0.046, 0, 1.6425), v(0.1435, 0.038, 0.1405), v(1, 0, 0.05), around = 22, rings = 16)
        look(0x0E1318, Finish.GLASS)
        ellipsoid(v(0.079, 0, 1.652), v(0.1265, 0.1225, 0.060), v(1, 0, -0.08), around = 30, rings = 12)
        look(0x15171A)
        tube(v(-0.030, 0, 1.480), v(0.020, 0, 1.560), 0.066f, 14, 0.075f)

        // Legs: jeans with knee pads, boots.
        part = BODY
        leg(-1f, down = false)
        part = LEG_UP
        leg(1f, down = false)
        part = LEG_DOWN
        leg(1f, down = true)
    }

    private fun ModelBuilder.leg(side: Float, down: Boolean) {
        fun at(x: Double, y: Double, z: Double) = v(x, y * side, z)
        val knee = if (down) at(0.105, 0.285, 0.600) else at(0.150, 0.215, 0.800)
        val ankle = if (down) at(0.010, 0.345, 0.190) else at(-0.135, 0.190, 0.500)
        look(0x31415A)
        tube(
            listOf(at(-0.300, 0.075, 0.905), at(-0.200, 0.120, 0.900), (at(-0.200, 0.120, 0.900) + knee) * 0.5f + v(0, 0.012 * side, 0.012), knee, (knee + ankle) * 0.5f + v(-0.015, 0, 0), ankle),
            listOf(0.092f, 0.096f, 0.084f, 0.066f, 0.062f, 0.048f), 16, smooth = 4,
        )
        look(0x3A3F48)
        ellipsoid(knee + v(0.018, 0.004 * side, 0.004), v(0.056, 0.056, 0.056), if (down) v(1, 0, 0.4) else v(1, 0, -0.8))
        look(0x111214)
        val foot = if (down) at(0.060, 0.350, 0.040) else at(-0.065, 0.195, 0.418)
        tube(listOf(ankle + v(0.004, 0, 0.055), ankle + v(0.0, 0, -0.02), foot + v(-0.060, 0, 0.035)), listOf(0.058f, 0.054f, 0.052f), 14, smooth = 3)
        val tilt = if (down) v(1, 0, 0) else v(1, 0, -0.12)
        ellipsoid(foot, v(0.145, 0.049, 0.044), tilt)
        look(0x2A2C2F)
        box(foot + v(0, 0, -0.030), v(0.125, 0.042, 0.010), tilt, bevel = 0.006f)
    }
}
