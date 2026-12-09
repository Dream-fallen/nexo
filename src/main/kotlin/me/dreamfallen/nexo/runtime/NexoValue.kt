// Sealed interface (NumVal, ComplexVal, Vec3Val, QuatVal, StrVal, ObjVal, NullVal)
package me.dreamfallen.nexo.runtime

import org.joml.Quaterniond
import org.joml.Vector2d
import org.joml.Vector3d

/**
 * Runtime representation of every value inside a Nexo script.
 * Handles cross-language truthiness, type coercion, and R/W object property access.
 */
sealed class NexoValue {

    data object Null : NexoValue() {
        override fun toString(): String = "null"
    }

    data class Bool(val value: Boolean) : NexoValue() {
        override fun toString(): String = value.toString()
    }

    data class Num(val value: Double) : NexoValue() {
        fun isInt(): Boolean = value % 1.0 == 0.0 && value in Long.MIN_VALUE.toDouble()..Long.MAX_VALUE.toDouble()
        fun asInt(): Int = value.toInt()
        fun asLong(): Long = value.toLong()
        fun asFloat(): Float = value.toFloat()

        override fun toString(): String =
            if (isInt()) value.toLong().toString() else value.toString()
    }

    data class Str(val value: String) : NexoValue() {
        override fun toString(): String = value
    }

    data class ListVal(val elements: MutableList<NexoValue>) : NexoValue() {
        override fun toString(): String = elements.joinToString(", ", "[", "]")
    }

    data class MapVal(val entries: MutableMap<String, NexoValue>) : NexoValue() {
        override fun toString(): String =
            entries.entries.joinToString(", ", "{", "}") { "${it.key}: ${it.value}" }
    }

    // Spatial & Math Value Types (JOML + Complex)
    data class Vec3(val value: Vector3d) : NexoValue() {
        override fun toString(): String = "vec(${value.x}, ${value.y}, ${value.z})"
    }

    data class Vec2(val value: Vector2d) : NexoValue() {
        override fun toString(): String = "vec2(${value.x}, ${value.y})"
    }

    data class Quat(val value: Quaterniond) : NexoValue() {
        override fun toString(): String = "quat(${value.x}, ${value.y}, ${value.z}, ${value.w})"
    }

    data class ComplexVal(val re: Double, val im: Double) : NexoValue() {
        override fun toString(): String = if (im >= 0) "$re+${im}i" else "$re${im}i"
    }

    /**
     * Wraps live Bukkit/Paper objects (Player, Entity, Block, ItemStack, World, Location, Inventory)
     * with unified property getters/setters and bound methods.
     */
    abstract class BoundObject(val typeName: String) : NexoValue() {
        abstract fun getProperty(name: String): NexoValue?
        open fun setProperty(name: String, value: NexoValue) {
            throw NexoRuntimeException("Property '$name' on $typeName is read-only or does not exist.")
        }
        override fun toString(): String = "<$typeName>"
    }

    /**
     * Wraps native Kotlin functions, user-defined functions, and closures.
     */
    fun interface Callable {
        fun call(interpreter: Interpreter, args: List<NexoValue>, namedArgs: Map<String, NexoValue>): NexoValue
    }

    data class Func(
        val name: String,
        val callable: Callable
    ) : NexoValue() {
        override fun toString(): String = "<fn $name>"
    }

    // --- Shared Cross-Language Helpers ---

    fun isTruthy(): Boolean = when (this) {
        is Null -> false
        is Bool -> value
        is Num -> value != 0.0 && !value.isNaN()
        is Str -> value.isNotEmpty()
        is ListVal -> elements.isNotEmpty()
        is MapVal -> entries.isNotEmpty()
        else -> true
    }

    fun asDouble(context: String = "number"): Double = when (this) {
        is Num -> value
        is Bool -> if (value) 1.0 else 0.0
        is Str -> value.toDoubleOrNull()
            ?: throw NexoRuntimeException("Expected $context, got non-numeric string '$value'")
        else -> throw NexoRuntimeException("Expected $context, got ${this::class.simpleName}")
    }

    fun asString(): String = when (this) {
        is Str -> value
        is Null -> "null"
        else -> toString()
    }

    companion object {
        fun of(raw: Any?): NexoValue = when (raw) {
            null -> Null
            is NexoValue -> raw
            is Boolean -> Bool(raw)
            is Number -> Num(raw.toDouble())
            is String -> Str(raw)
            is Vector3d -> Vec3(raw)
            is Vector2d -> Vec2(raw)
            is Quaterniond -> Quat(raw)
            is List<*> -> ListVal(raw.map { of(it) }.toMutableList())
            is Map<*, *> -> MapVal(raw.entries.associate { it.key.toString() to of(it.value) }.toMutableMap())
            else -> throw NexoRuntimeException("Unsupported value type: ${raw::class.qualifiedName}")
        }
    }
}

class NexoRuntimeException(message: String, val line: Int = -1) : RuntimeException(
    if (line > 0) "[Line $line] $message" else message
)
