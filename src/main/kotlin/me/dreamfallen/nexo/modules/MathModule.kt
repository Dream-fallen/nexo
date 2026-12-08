// Scalar, complex, trig, JOML Vector3d and Quaterniond
package me.dreamfallen.nexo.modules

import me.dreamfallen.nexo.runtime.Complex
import me.dreamfallen.nexo.runtime.NexoValue
import me.dreamfallen.nexo.runtime.NexoValue.*
import org.joml.Quaterniond
import org.joml.Vector3d
import java.util.concurrent.ThreadLocalRandom
import kotlin.math.*

class MathModule : NexoModule {
    override val name: String = "math"

    private fun NexoValue.asDouble(): Double = when (this) {
        is Num -> value
        is Bool -> if (value) 1.0 else 0.0
        else -> error("Expected number, got $this")
    }

    private fun NexoValue.asComplex(): Complex = when (this) {
        is ComplexVal -> value
        is Num -> Complex(value, 0.0)
        else -> error("Expected complex or number, got $this")
    }

    private fun NexoValue.asVec3(): Vector3d = when (this) {
        is Vec3 -> Vector3d(value)
        else -> error("Expected vec3, got $this")
    }

    private fun NexoValue.asQuat(): Quaterniond = when (this) {
        is Quat -> Quaterniond(value)
        else -> error("Expected quat, got $this")
    }

    private fun fn1(block: (Double) -> Double) = NexoCallable { args, _ ->
        Num(block(args[0].asDouble()))
    }

    private fun fn2(block: (Double, Double) -> Double) = NexoCallable { args, _ ->
        Num(block(args[0].asDouble(), args[1].asDouble()))
    }

    override fun constants(): Map<String, NexoValue> = mapOf(
        // Core Mathematical
        "pi" to Num(PI),
        "tau" to Num(2.0 * PI),
        "eul" to Num(E),
        "phi" to Num((1.0 + sqrt(5.0)) / 2.0),
        "sqrt2" to Num(sqrt(2.0)),
        "ln2" to Num(ln(2.0)),
        "ln10" to Num(ln(10.0)),
        "deg2rad" to Num(PI / 180.0),
        "rad2deg" to Num(180.0 / PI),
        "inf" to Num(Double.POSITIVE_INFINITY),
        "ninf" to Num(Double.NEGATIVE_INFINITY),
        "nan" to Num(Double.NaN),
        "i" to ComplexVal(Complex(0.0, 1.0)),

        // Minecraft 1.20.6+ Constants
        "tps" to Num(20.0),
        "tick" to Num(0.05),
        "chunk" to Num(16.0),
        "stack" to Num(64.0),
        "minheight" to Num(-64.0),
        "maxheight" to Num(320.0),
        "sealevel" to Num(62.0),
        "gravity" to Num(0.08),
        "drag" to Num(0.98),

        // Vector & Quaternion Unit Constants
        "vzero" to Vec3(Vector3d(0.0, 0.0, 0.0)),
        "vone" to Vec3(Vector3d(1.0, 1.0, 1.0)),
        "vup" to Vec3(Vector3d(0.0, 1.0, 0.0)),
        "vdown" to Vec3(Vector3d(0.0, -1.0, 0.0)),
        "vnorth" to Vec3(Vector3d(0.0, 0.0, -1.0)),
        "vsouth" to Vec3(Vector3d(0.0, 0.0, 1.0)),
        "veast" to Vec3(Vector3d(1.0, 0.0, 0.0)),
        "vwest" to Vec3(Vector3d(-1.0, 0.0, 0.0)),
        "qidentity" to Quat(Quaterniond(0.0, 0.0, 0.0, 1.0))
    )

    override fun functions(): Map<String, List<NexoCallable>> = mapOf(
        // 1. Basic & Rounding
        "abs" to listOf(
            NexoCallable { args, _ ->
                when (val v = args[0]) {
                    is ComplexVal -> Num(v.value.abs())
                    is Vec3 -> Num(v.value.length())
                    else -> Num(abs(v.asDouble()))
                }
            }
        ),
        "sign" to listOf(fn1 { sign(it) }),
        "floor" to listOf(fn1 { floor(it) }),
        "ceil" to listOf(fn1 { ceil(it) }),
        "round" to listOf(fn1 { round(it) }),
        "fract" to listOf(fn1 { it - floor(it) }),
        "mod" to listOf(fn2 { a, b -> Math.floorMod(a.toLong(), b.toLong()).toDouble() }),
        "fmod" to listOf(fn2 { a, b -> a % b }),
        "copysign" to listOf(fn2 { x, y -> x.withSign(y) }),

        // 2. Bounds, Interpolation & Game Motion
        "min" to listOf(NexoCallable { args, _ -> Num(args.minOf { it.asDouble() }) }),
        "max" to listOf(NexoCallable { args, _ -> Num(args.maxOf { it.asDouble() }) }),
        "clamp" to listOf(NexoCallable { args, _ ->
            Num(args[0].asDouble().coerceIn(args[1].asDouble(), args[2].asDouble()))
        }),
        "lerp" to listOf(NexoCallable { args, _ ->
            val (a, b, t) = Triple(args[0].asDouble(), args[1].asDouble(), args[2].asDouble())
            Num(a + (b - a) * t)
        }),
        "invlerp" to listOf(NexoCallable { args, _ ->
            val (a, b, v) = Triple(args[0].asDouble(), args[1].asDouble(), args[2].asDouble())
            Num((v - a) / (b - a))
        }),
        "map" to listOf(NexoCallable { args, _ ->
            val x = args[0].asDouble()
            val imin = args[1].asDouble(); val imax = args[2].asDouble()
            val omin = args[3].asDouble(); val omax = args[4].asDouble()
            Num(omin + ((x - imin) / (imax - imin)) * (omax - omin))
        }),
        "smoothstep" to listOf(NexoCallable { args, _ ->
            val e0 = args[0].asDouble(); val e1 = args[1].asDouble(); val x = args[2].asDouble()
            val t = ((x - e0) / (e1 - e0)).coerceIn(0.0, 1.0)
            Num(t * t * (3.0 - 2.0 * t))
        }),
        "wrap" to listOf(NexoCallable { args, _ ->
            val x = args[0].asDouble(); val min = args[1].asDouble(); val max = args[2].asDouble()
            val range = max - min
            Num((((x - min) % range) + range) % range + min)
        }),

        // 3. Powers, Roots & Logarithms
        "sqrt" to listOf(fn1 { sqrt(it) }),
        "rsqrt" to listOf(fn1 { 1.0 / sqrt(it) }),
        "cbrt" to listOf(fn1 { cbrt(it) }),
        "pow" to listOf(fn2 { a, b -> a.pow(b) }),
        "exp" to listOf(fn1 { exp(it) }),
        "exp2" to listOf(fn1 { 2.0.pow(it) }),
        "ln" to listOf(fn1 { ln(it) }),
        "log10" to listOf(fn1 { log10(it) }),
        "log2" to listOf(fn1 { log2(it) }),
        "log" to listOf(fn2 { a, b -> log(a, b) }),

        // 4. Trigonometry & Hyperbolics (Supports both Real & Complex)
        "deg" to listOf(fn1 { Math.toDegrees(it) }),
        "rad" to listOf(fn1 { Math.toRadians(it) }),
        "sin" to listOf(NexoCallable { args, _ ->
            when (val v = args[0]) {
                is ComplexVal -> ComplexVal(Complex(sin(v.value.re) * cosh(v.value.im), cos(v.value.re) * sinh(v.value.im)))
                else -> Num(sin(v.asDouble()))
            }
        }),
        "cos" to listOf(NexoCallable { args, _ ->
            when (val v = args[0]) {
                is ComplexVal -> ComplexVal(Complex(cos(v.value.re) * cosh(v.value.im), -sin(v.value.re) * sinh(v.value.im)))
                else -> Num(cos(v.asDouble()))
            }
        }),
        "tan" to listOf(fn1 { tan(it) }),
        "sec" to listOf(fn1 { 1.0 / cos(it) }),
        "csc" to listOf(fn1 { 1.0 / sin(it) }),
        "cot" to listOf(fn1 { 1.0 / tan(it) }),
        "asin" to listOf(fn1 { asin(it) }),
        "acos" to listOf(fn1 { acos(it) }),
        "atan" to listOf(fn1 { atan(it) }),
        "atan2" to listOf(fn2 { y, x -> atan2(y, x) }),
        "hypot" to listOf(fn2 { a, b -> hypot(a, b) }),
        "sinh" to listOf(fn1 { sinh(it) }),
        "cosh" to listOf(fn1 { cosh(it) }),
        "tanh" to listOf(fn1 { tanh(it) }),
        "asinh" to listOf(fn1 { asinh(it) }),
        "acosh" to listOf(fn1 { acosh(it) }),
        "atanh" to listOf(fn1 { atanh(it) }),

        // 5. Vectors & 3D Spatial Math (JOML)
        "vec" to listOf(NexoCallable { args, _ ->
            Vec3(Vector3d(args[0].asDouble(), args[1].asDouble(), args[2].asDouble()))
        }),
        "vec2" to listOf(NexoCallable { args, _ ->
            Vec3(Vector3d(args[0].asDouble(), 0.0, args[1].asDouble()))
        }),
        "vx" to listOf(NexoCallable { args, _ -> Num(args[0].asVec3().x) }),
        "vy" to listOf(NexoCallable { args, _ -> Num(args[0].asVec3().y) }),
        "vz" to listOf(NexoCallable { args, _ -> Num(args[0].asVec3().z) }),
        "len" to listOf(NexoCallable { args, _ -> Num(args[0].asVec3().length()) }),
        "mag" to listOf(NexoCallable { args, _ -> Num(args[0].asVec3().length()) }),
        "dist" to listOf(NexoCallable { args, _ -> Num(args[0].asVec3().distance(args[1].asVec3())) }),
        "norm" to listOf(NexoCallable { args, _ ->
            val v = args[0].asVec3()
            Vec3(if (v.lengthSquared() == 0.0) Vector3d() else v.normalize())
        }),
        "dot" to listOf(NexoCallable { args, _ -> Num(args[0].asVec3().dot(args[1].asVec3())) }),
        "cross" to listOf(NexoCallable { args, _ -> Vec3(args[0].asVec3().cross(args[1].asVec3())) }),
        "vlerp" to listOf(NexoCallable { args, _ ->
            Vec3(args[0].asVec3().lerp(args[1].asVec3(), args[2].asDouble()))
        }),
        "dir" to listOf(NexoCallable { args, _ ->
            val yawRad = Math.toRadians(-args[0].asDouble())
            val pitchRad = Math.toRadians(-args[1].asDouble())
            val xz = cos(pitchRad)
            Vec3(Vector3d(xz * sin(yawRad), sin(pitchRad), xz * cos(yawRad)).normalize())
        }),

        // 6. Quaternions (JOML)
        "quat" to listOf(NexoCallable { args, _ ->
            Quat(Quaterniond(args[0].asDouble(), args[1].asDouble(), args[2].asDouble(), args[3].asDouble()))
        }),
        "axis_angle" to listOf(NexoCallable { args, _ ->
            val axis = args[0].asVec3().normalize()
            Quat(Quaterniond().fromAxisAngleDeg(axis, args[1].asDouble()))
        }),
        "qmul" to listOf(NexoCallable { args, _ -> Quat(args[0].asQuat().mul(args[1].asQuat())) }),
        "qinv" to listOf(NexoCallable { args, _ -> Quat(args[0].asQuat().conjugate()) }),
        "qrot" to listOf(NexoCallable { args, _ -> Quat(args[0].asQuat()).value.transform(args[1].asVec3()).let(::Vec3) }),
        "slerp" to listOf(NexoCallable { args, _ ->
            Quat(args[0].asQuat().slerp(args[1].asQuat(), args[2].asDouble()))
        }),

        // 7. Complex Numbers
        "complex" to listOf(NexoCallable { args, _ -> ComplexVal(Complex(args[0].asDouble(), args[1].asDouble())) }),
        "polar" to listOf(NexoCallable { args, _ -> ComplexVal(Complex.polar(args[0].asDouble(), args[1].asDouble())) }),
        "re" to listOf(NexoCallable { args, _ -> Num(args[0].asComplex().re) }),
        "im" to listOf(NexoCallable { args, _ -> Num(args[0].asComplex().im) }),
        "arg" to listOf(NexoCallable { args, _ -> Num(args[0].asComplex().arg()) }),
        "conj" to listOf(NexoCallable { args, _ -> ComplexVal(args[0].asComplex().conj()) }),
        "cnorm" to listOf(NexoCallable { args, _ -> Num(args[0].asComplex().normSq()) }),
        // 8. RNG
        "random" to listOf(NexoCallable { args, _ ->
          val min = if (args.isEmpty()) 0.0 else args[0].asDouble()
          val max = if (args.size < 2) 1.0 else args[1].asDouble()
          Num(ThreadLocalRandom.current().nextDouble(min, max))
        }),
        "randint" to listOf(NexoCallable { args, _ ->
          Num(ThreadLocalRandom.current().nextLong(args[0].asDouble().toLong(), args[1].asDouble().toLong() + 1).toDouble())
        }),
        "chance" to listOf(NexoCallable { args, _ ->
          val p = args[0].asDouble().let { if (it > 1.0) it / 100.0 else it }
          Bool(ThreadLocalRandom.current().nextDouble() < p)
        })
    )
}
