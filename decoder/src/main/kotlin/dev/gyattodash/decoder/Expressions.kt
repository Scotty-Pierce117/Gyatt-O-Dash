package dev.gyattodash.decoder

import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.asin
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * The v1 expression AST from `docs/spec/bundle-v1.md`.
 *
 * A string literal is deliberately absent: it cannot be represented, and the
 * exporter must refuse an expression that needs one.
 */
@Serializable
sealed class Expr {
    @Serializable
    @SerialName("num")
    data class Num(val v: Double) : Expr()

    @Serializable
    @SerialName("var")
    data class Var(val name: String) : Expr()

    @Serializable
    @SerialName("un")
    data class Un(val op: String, val a: Expr) : Expr()

    @Serializable
    @SerialName("bin")
    data class Bin(val op: String, val a: Expr, val b: Expr) : Expr()

    @Serializable
    @SerialName("tern")
    data class Tern(val c: Expr, val t: Expr, val f: Expr) : Expr()

    @Serializable
    @SerialName("call")
    data class Call(val fn: String, val args: List<Expr>) : Expr()
}

class ExpressionException(message: String) : Exception(message)

/**
 * Evaluates the v1 AST with **LibreTune's semantics**, not IEEE-754's.
 *
 * The desktop is what the driver sees, so where the two disagree the desktop
 * wins — division by zero yields 0, an unknown variable is 0, bitwise operands
 * truncate to 64-bit integers. `docs/spec/fixtures/frames/frames-v1.json` pins
 * every rule here; `GoldenVectorsTest` fails if this drifts.
 */
object Expressions {

    fun evaluate(expr: Expr, vars: Map<String, Double>): Double = when (expr) {
        is Expr.Num -> expr.v
        // Unknown variables read as 0 rather than failing the whole channel.
        is Expr.Var -> vars[expr.name.lowercase()] ?: 0.0
        is Expr.Un -> when (expr.op) {
            "-" -> -evaluate(expr.a, vars)
            "!" -> bool(!truthy(evaluate(expr.a, vars)))
            "~" -> evaluate(expr.a, vars).toLong().inv().toDouble()
            else -> throw ExpressionException("unknown unary operator '${expr.op}'")
        }
        is Expr.Bin -> binary(
            expr.op,
            evaluate(expr.a, vars),
            evaluate(expr.b, vars),
        )
        is Expr.Tern ->
            if (truthy(evaluate(expr.c, vars))) evaluate(expr.t, vars) else evaluate(expr.f, vars)
        is Expr.Call -> call(expr.fn, expr.args.map { evaluate(it, vars) })
    }

    /** "Non-zero and not NaN", matching the desktop's `Value::as_bool`. */
    private fun truthy(x: Double): Boolean = x != 0.0 && !x.isNaN()

    private fun bool(b: Boolean): Double = if (b) 1.0 else 0.0

    private fun binary(op: String, l: Double, r: Double): Double = when (op) {
        "+" -> l + r
        "-" -> l - r
        "*" -> l * r
        // Division and modulo by zero are 0.0 in the desktop, not Infinity/NaN.
        "/" -> if (r == 0.0) 0.0 else l / r
        "%" -> if (r == 0.0) 0.0 else l % r
        "==" -> bool(l == r)
        "!=" -> bool(l != r)
        "<" -> bool(l < r)
        ">" -> bool(l > r)
        "<=" -> bool(l <= r)
        ">=" -> bool(l >= r)
        "&&" -> bool(truthy(l) && truthy(r))
        "||" -> bool(truthy(l) || truthy(r))
        "&" -> (l.toLong() and r.toLong()).toDouble()
        "|" -> (l.toLong() or r.toLong()).toDouble()
        "^" -> (l.toLong() xor r.toLong()).toDouble()
        "<<" -> shiftCount(r)?.let { l.toLong().shl(it) }?.toDouble() ?: 0.0
        ">>" -> shiftCount(r)?.let { l.toLong().shr(it) }?.toDouble() ?: 0.0
        else -> throw ExpressionException("unknown operator '$op'")
    }

    /** Out-of-range shift counts are 0 in the desktop, never a wrap. */
    private fun shiftCount(n: Double): Int? = if (n >= 0.0 && n < 64.0) n.toInt() else null

    private fun call(fn: String, args: List<Double>): Double = when (fn.lowercase()) {
        "abs" -> unary(fn, args) { abs(it) }
        "round" -> unary(fn, args) { roundHalfAwayFromZero(it) }
        "floor" -> unary(fn, args) { floor(it) }
        "ceil" -> unary(fn, args) { ceil(it) }
        "sqrt" -> unary(fn, args) { sqrt(it) }
        // `log` is the natural logarithm, as in the desktop.
        "log" -> unary(fn, args) { ln(it) }
        "exp" -> unary(fn, args) { exp(it) }
        "sin" -> unary(fn, args) { sin(it) }
        "cos" -> unary(fn, args) { cos(it) }
        "tan" -> unary(fn, args) { tan(it) }
        "asin" -> unary(fn, args) { asin(it) }
        "acos" -> unary(fn, args) { acos(it) }
        "atan" -> unary(fn, args) { atan(it) }
        "pow" -> binaryFn(fn, args) { x, y -> x.pow(y) }
        "atan2" -> binaryFn(fn, args) { x, y -> atan2(x, y) }
        "min" -> variadic(fn, args) { a, b -> min(a, b) }
        "max" -> variadic(fn, args) { a, b -> max(a, b) }
        else -> throw ExpressionException("unsupported function '$fn'")
    }

    /**
     * Rust's `f64::round` rounds halves away from zero; Kotlin's `round()`
     * rounds them towards positive infinity. The vectors pin `round(-2.5)`.
     */
    private fun roundHalfAwayFromZero(x: Double): Double =
        if (x >= 0.0) floor(x + 0.5) else ceil(x - 0.5)

    private inline fun unary(fn: String, args: List<Double>, f: (Double) -> Double): Double {
        if (args.size != 1) throw ExpressionException("$fn expects 1 argument, got ${args.size}")
        return f(args[0])
    }

    private inline fun binaryFn(
        fn: String,
        args: List<Double>,
        f: (Double, Double) -> Double,
    ): Double {
        if (args.size != 2) throw ExpressionException("$fn expects 2 arguments, got ${args.size}")
        return f(args[0], args[1])
    }

    /** `min`/`max` take two or more arguments, as in the desktop. */
    private inline fun variadic(
        fn: String,
        args: List<Double>,
        f: (Double, Double) -> Double,
    ): Double {
        if (args.size < 2) {
            throw ExpressionException("$fn expects at least 2 arguments, got ${args.size}")
        }
        return args.drop(1).fold(args[0], f)
    }
}
