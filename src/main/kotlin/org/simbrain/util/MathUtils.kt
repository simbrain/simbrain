/**
 * Numeric utilities in Kotlin. Comparable to [SimbrainMath].
 */
package org.simbrain.util

import kotlinx.coroutines.*
import org.simbrain.util.math.SimbrainMath
import org.simbrain.util.stats.distributions.TwoValued
import smile.math.matrix.Matrix
import java.math.BigDecimal
import java.math.MathContext
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.min
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * Constant value for Math.log(10); used to approximate log 10.
 */
val LOG_10 = ln(10.0)

fun <T : Comparable<T>> T.clip(lowerBound: T, upperBound: T) =
    maxOf(minOf(lowerBound, upperBound), minOf(maxOf(upperBound, lowerBound), this))

fun <T : Comparable<T>> T.clip(range: ClosedRange<T>) =
    maxOf(minOf(range.start, range.endInclusive), minOf(maxOf(range.endInclusive, range.start), this))

/**
 * Reference: https://stackoverflow.com/a/23088000
 */
fun Double.format(precision: Int) = "%.${precision}f".format(this)
fun Double.roundToString(precision: Int) = format(precision)

/**
 * Format with at most [maxPrecision] fractional digits, removing trailing zeroes while retaining
 * [minPrecision] digits. This is useful for compact labels where fixed-width decimals add clutter.
 */
fun Double.formatAdaptive(maxPrecision: Int, minPrecision: Int = 1): String {
    require(minPrecision >= 0) { "Minimum precision must be non-negative" }
    require(maxPrecision >= minPrecision) { "Maximum precision must be at least the minimum precision" }

    val formatted = format(maxPrecision)
    val removableZeroes = (maxPrecision - minPrecision).coerceAtMost(formatted.takeLastWhile { it == '0' }.length)
    val trimmed = formatted.dropLast(removableZeroes)
    val endsInDecimalSeparator = trimmed.lastOrNull().let { it == '.' || it == ',' }
    val withoutEmptyFraction = if (minPrecision == 0 && endsInDecimalSeparator) {
        trimmed.dropLast(1)
    } else {
        trimmed
    }
    return withoutEmptyFraction.removePrefix("-").let { magnitude ->
        if (magnitude.all { it == '0' || it == '.' || it == ',' }) magnitude else withoutEmptyFraction
    }
}

/**
 * Format to [digits] significant digits for compact value readouts, dropping trailing zeroes. Magnitudes below 1e-3
 * or at least 1e4 use scientific notation so tiny and huge values stay short.
 */
fun Double.formatSignificant(digits: Int): String {
    require(digits > 0) { "Significant digits must be positive" }
    if (isNaN() || isInfinite()) return toString()
    if (this == 0.0) return "0"
    val magnitude = abs(this)
    return if (magnitude >= 1e-3 && magnitude < 1e4) {
        BigDecimal(this).round(MathContext(digits)).stripTrailingZeros().toPlainString()
    } else {
        "%.${digits - 1}e".format(Locale.ROOT, this)
    }
}

fun Double.roundTo(precision: Int) = "%.${precision}f".format(this).toDouble()

fun DoubleArray.summedSquares() =
    sumOf { it * it }

infix fun Iterable<Double>.squaredError(other: Iterable<Double>) =
    this.zip(other).map { (a, b) -> (a - b).let { it * it } }

infix fun Iterable<Double>.sse(other: Iterable<Double>) = (this squaredError other).sum()

infix fun Iterable<Double>.mse(other: Iterable<Double>) = (this squaredError other).average()

infix fun DoubleArray.squaredError(other: DoubleArray) =
    this.zip(other).map { (a, b) -> (a - b).let { it * it } }

infix fun DoubleArray.dot(other: DoubleArray) = this.zip(other).sumOf { (a, b) -> a * b }

infix fun DoubleArray.sse(other: DoubleArray) = (this squaredError other).sum()

infix fun DoubleArray.mse(other: DoubleArray) = (this squaredError other).average()

@JvmName("squaredErrorInt")
infix fun Iterable<Int>.squaredError(other: Iterable<Int>) = this.zip(other).map { (a, b) -> (a - b).let { it * it } }

@JvmName("sseInt")
infix fun Iterable<Int>.sse(other: Iterable<Int>) = (this squaredError other).sum()

@JvmName("mseInt")
infix fun Iterable<Int>.mse(other: Iterable<Int>) = (this squaredError other).average()

/**
 * Creates a one-hot vector (represented with a Smile Matrix) with [size] elements, and [index] set to [amount], the
 * "hot" value, and the rest set to 0. Zero-indexed.
 */
fun getOneHot(index: Int, size: Int, amount: Double = 1.0): Matrix {
    if (index < 0 || index >= size) {
        throw IllegalArgumentException("Index $index of one-hot vector with $size components must be between 0 and $size")
    }
    val ret = Matrix(size, 1)
    ret[index, 0] = amount
    return ret
}

fun getOneHotArray(index: Int, size: Int, amount: Double = 1.0): DoubleArray {
    val ret = DoubleArray(size)
    ret[index] = amount
    return ret
}

fun getDiagonal2DDoubleArray(rows: Int, cols: Int): Array<DoubleArray> {
    return Matrix.eye(rows, cols).toArray()
}

/**
 * https://stackoverflow.com/questions/7513434/convert-a-double-array-to-a-float-array
 */
fun DoubleArray.toFloatArray(): FloatArray {
    return map { it.toFloat() }.toFloatArray()
}
fun FloatArray.toDoubleArray(): DoubleArray {
    return map { it.toDouble() }.toDoubleArray()
}
fun IntArray.toDoubleArray(): DoubleArray {
    return map { it.toDouble() }.toDoubleArray()
}
fun DoubleArray.toIntArray(): IntArray {
    return map { it.toInt() }.toIntArray()
}

fun Any?.isRealValued(): Boolean {
        return this is Double || this is Float
}

fun Any?.isIntegerValued(): Boolean {
        return this is Short || this is Long ||  this is Int || this is Byte
}

/**
 * Return a string representation of a 2-d array in the form of a list of list of doubles
 */
@JvmName("listOfListToCSV")
fun List<List<Double>>.toCsvString(): String {
    return joinToString("\n") { it.joinToString(",") }
}

@JvmName("listOfArrayToCSV")
fun List<DoubleArray>.toCsvString(): String {
    return joinToString("\n") { it.joinToString(",") }
}

/**
 * https://en.wikipedia.org/wiki/Geometric_progression
 *  a, ar, ar^2, ...
 */
fun createGeometricProgression(initialValue: Double, ratio: Double): Sequence<Double> {
    return sequence{
        var current = initialValue
        while (true) {
            yield(current)
            current *= ratio
        }
    }
}

/**
 * Returns the vector sum of a list of arrays.
 */
fun List<DoubleArray>.sum(): DoubleArray {
    return reduce(SimbrainMath::addVector)
}

/**
 * Create a sequence of double starting at start, incremented by step, and stopping at stop.
 */
fun makeDoubleSequence(start: Double, stop: Double, step: Double): Sequence<Double> {
    return sequence {
        var current = start
        while (current <= stop) {
            yield(current)
            current += step
        }
    }
}

/**
 * Apply a function to a sequence of doubles and return the result as [f(start),....f(stop)].
 * Useful to create display strings or strings that can be pasted into numpy arrays for example.
 */
fun makeStringArray(start: Double, stop: Double, f: (Double) -> Double, step: Double = 1.0): String {
    return "[${makeDoubleSequence(start, stop, step).map(f).joinToString(",")}]"
}

/**
 * Parse the provided value into a double if possible, else throw an exception
 */
fun tryParsingDouble(value: Any?): Double {
    if (value is Double) {
        return value
    }
    if (value is String) {
        return value.toDouble()
    }
    if (value is Int) {
        return value.toDouble()
    }
    throw NumberFormatException("Tried to parse a value that was not double into double")
}

/**
 * Parse the provided value into an integer if possible, else throw an exception.
 */
fun tryParsingInt(value: Any?): Int {
    if (value is Int) {
        return value
    }
    if (value is String) {
        return value.toInt()
    }
    if (value is Double) {
        return value.toInt()
    }
    throw NumberFormatException("Tried to parse a value that was not int into int")
}

fun DoubleArray.minus(other: DoubleArray): DoubleArray {
    return zip(other).map { (a, b) -> a - b }.toDoubleArray()
}

/**
 * Return a string representation of the vector rounded to the specified precision
 */
fun DoubleArray.format(precision: Int): String {
    return joinToString(",") { it.format(precision) }
}

fun DoubleArray.euclideanDistance(other: DoubleArray) = this.zip(other) { a, b -> (a - b) * (a - b) }
    .sum()
    .let { sqrt(it) }

operator fun FloatArray.minus(other: FloatArray) = (this zip other).map { (a, b) -> a - b }.toFloatArray()

operator fun FloatArray.div(scalar: Float) = map { it / scalar }.toFloatArray()

operator fun FloatArray.times(scalar: Float) = map { it * scalar }.toFloatArray()

fun createMatrix(m: Int, n: Int, binaryOperation: (i: Int, j: Int) -> Double): Array<DoubleArray> {
    val matrix = Array(m) { DoubleArray(n) }
    for (i in 0 until m) {
        for (j in 0 until n) {
            matrix[i][j] = binaryOperation(i, j)
        }
    }
    return matrix
}

/**
 * Creates a symmetric matrix using coroutines for parallelism. Only computes the upper triangle
 * and mirrors it, cutting work in half. Rows are processed concurrently on [Dispatchers.Default].
 *
 * Supports cancellation via the coroutine scope and reports progress via [onProgress] (0..100).
 *
 * @param diagonal the value to place on the diagonal (e.g. 1.0 for correlation)
 * @param onProgress called with percentage complete (0..100)
 */
suspend fun createSymmetricMatrix(
    n: Int,
    diagonal: Double = 1.0,
    onProgress: (Int) -> Unit = {},
    operation: (i: Int, j: Int) -> Double
): Array<DoubleArray> = coroutineScope {
    val matrix = Array(n) { DoubleArray(n) }
    for (i in 0 until n) {
        matrix[i][i] = diagonal
    }
    val totalPairs = n.toLong() * (n - 1) / 2
    val completedPairs = AtomicLong(0)
    (0 until n).map { i ->
        async(Dispatchers.Default) {
            for (j in i + 1 until n) {
                ensureActive()
                val value = operation(i, j)
                matrix[i][j] = value
                matrix[j][i] = value
                val done = completedPairs.incrementAndGet()
                if (done % n == 0L) {
                    onProgress(if (totalPairs > 0) (done * 100 / totalPairs).toInt() else 100)
                }
            }
        }
    }.awaitAll()
    matrix
}

suspend fun computeCorrelationMatrix(data: Array<DoubleArray>, onProgress: (Int) -> Unit = {}) =
    createSymmetricMatrix(data.size, onProgress = onProgress) { i, j ->
        computeCorrelation(data[i], data[j])
    }

suspend fun computeCovarianceMatrix(data: Array<DoubleArray>, onProgress: (Int) -> Unit = {}) =
    createSymmetricMatrix(data.size, onProgress = onProgress) { i, j ->
        computeCovariance(data[i], data[j])
    }

suspend fun computeSimilarityMatrix(data: Array<DoubleArray>, onProgress: (Int) -> Unit = {}) =
    createSymmetricMatrix(data.size, diagonal = 0.0, onProgress = onProgress) { i, j ->
        data[i].euclideanDistance(data[j])
    }

suspend fun computeCosineSimilarityMatrix(data: Array<DoubleArray>, onProgress: (Int) -> Unit = {}) =
    createSymmetricMatrix(data.size, onProgress = onProgress) { i, j ->
        smile.math.MathEx.cos(data[i], data[j])
    }

suspend fun computeDotProductMatrix(data: Array<DoubleArray>, onProgress: (Int) -> Unit = {}) =
    createSymmetricMatrix(data.size, onProgress = onProgress) { i, j ->
        data[i] dot data[j]
    }

fun DoubleArray.outerProduct(other: DoubleArray) = toColumnVector().mt(other.toColumnVector())


context(random: Random)
fun ClosedRange<Double>.sample() = random.nextDouble(start, endInclusive)

/**
 * Add the entries of a double array to another double array and return the result as a new array.
 */
fun DoubleArray.add(other: DoubleArray) = (this zip other).map { (a, b) -> a + b }.toDoubleArray()

/**
 * Add the entries of a double array in-place to a double array.
 */
fun DoubleArray.addi(other: DoubleArray) {
    val size = min(this.size, other.size)
    for (i in 0 until size) {
        this[i] += other[i]
    }
}

fun Matrix.twoValueRandomize(lower: Double, upper: Double): Matrix = apply { randomize(TwoValued(lower, upper)) }

fun Matrix.binaryRandomize() = apply { twoValueRandomize(0.0, 1.0) }

fun Matrix.bipolarRandomize() = apply { twoValueRandomize(-1.0, 1.0) }

fun MutableList<MutableList<Double>>.twoValueRandomize(lower: Double, upper: Double) = apply { randomize(TwoValued(lower, upper)) }

fun MutableList<MutableList<Double>>.binaryRandomize() = apply { twoValueRandomize(0.0, 1.0) }

fun MutableList<MutableList<Double>>.bipolarRandomize() = apply { twoValueRandomize(-1.0, 1.0) }

/**
 * Convert 0 to -1 in order to convert binary vectors like (0,1) to bipolar vectors like (-1,1)
 */
fun bipolar(inputVal: Double): Double {
    return if (inputVal == 0.0) -1.0 else inputVal
}

/**
 * Convert values to binary based on sign.
 */
fun binary(inputVal: Double): Double {
    return if (inputVal > 0.0) 1.0 else 0.0
}

/**
 * Perturbs a binary-valued DoubleArray by flipping exactly [hammingDistance] values (0.0 ↔ 1.0).
 *
 * Assumes the array contains only 0.0 and 1.0 values.
 *
 * @param hammingDistance The number of bits to flip.
 * @return A new DoubleArray with the specified Hamming distance from the original.
 */
fun DoubleArray.perturbBinaryByHammingDistance(hammingDistance: Int): DoubleArray {
    require(hammingDistance <= size) {
        "Hamming distance ($hammingDistance) cannot exceed array size (${this.size})"
    }

    val result = this.copyOf()
    val indicesToFlip = indices.shuffled().take(hammingDistance)

    for (i in indicesToFlip) {
        result[i] = if (result[i] == 0.0) 1.0 else 0.0
    }

    return result
}

/**
 * Perturbs a DoubleArray so that the Euclidean distance from the original is approximately [distance].
 *
 * @param distance The target Euclidean distance.
 * @return A new DoubleArray that differs from the original by approximately [distance].
 */
fun DoubleArray.perturbByEuclideanDistance(distance: Double): DoubleArray {
    require(distance >= 0.0) { "Distance must be non-negative" }

    if (distance == 0.0) return this.copyOf()

    val n = this.size
    val result = this.copyOf()

    // Generate a random unit vector (direction)
    val direction = DoubleArray(n) { Random.nextDouble(-1.0, 1.0) }
    val norm = sqrt(direction.sumOf { it * it })
    val unitDirection = direction.map { it / norm }

    // Scale the direction vector by the target distance
    for (i in 0 until n) {
        result[i] += unitDirection[i] * distance
    }

    return result
}

// TODO: Use for unit tests
fun main() {
    //print(Matrix(10,10).binaryRandomize())
    //print(Matrix(10,10).bipolarRandomize())
    //print(Matrix(10,10).twoValueRandomize(-4.0, 4.0))

    //val binaryArray = doubleArrayOf(1.0, 0.0, 1.0, 0.0, 1.0)
    //val perturbed = binaryArray.perturbBinaryByHammingDistance(2)
    //println("Original:  ${binaryArray.joinToString()}")
    //println("Perturbed: ${perturbed.joinToString()}")

    val original = doubleArrayOf(1.0, 2.0, 3.0)
    val perturbed = original.perturbByEuclideanDistance(1.5)

    println("Original:  ${original.joinToString()}")
    println("Perturbed: ${perturbed.joinToString()}")
    println("Euclidean distance: ${original.euclideanDistance(perturbed)}")
}
