package app.popcan.store

import java.util.Random

interface Network

object Fuzz {
    private val iterations = System.getProperty("fuzz.iterations")?.toInt() ?: 2000
    private val seed = System.getProperty("fuzz.seed")?.toLong() ?: 20261217L

    fun bytes(name: String, seeds: List<ByteArray>, check: (ByteArray) -> Unit) {
        val random = Random(seed xor name.hashCode().toLong())
        for (sample in seeds) run(name, sample, check)
        repeat(iterations) {
            val base = seeds[random.nextInt(seeds.size)]
            run(name, if (random.nextInt(8) == 0) noise(random) else mutate(base, random), check)
        }
    }

    fun text(name: String, seeds: List<String>, check: (String) -> Unit) =
        bytes(name, seeds.map { it.encodeToByteArray() }) { check(it.decodeToString()) }

    private fun run(name: String, sample: ByteArray, check: (ByteArray) -> Unit) = try {
        check(sample)
    } catch (e: Throwable) {
        throw AssertionError("$name, seed $seed, input ${sample.joinToString("") { "%02x".format(it) }}", e)
    }

    private fun noise(random: Random) = ByteArray(random.nextInt(256)).also(random::nextBytes)

    private fun mutate(base: ByteArray, random: Random): ByteArray {
        var out = base.copyOf()
        repeat(1 + random.nextInt(4)) {
            val at = if (out.isEmpty()) 0 else random.nextInt(out.size)
            out = when (random.nextInt(6)) {
                0 -> if (out.isEmpty()) out else out.also { it[at] = random.nextInt(256).toByte() }
                1 -> out.copyOfRange(0, at)
                2 -> out.copyOfRange(0, at) + noise(random) + out.copyOfRange(at, out.size)
                3 -> out.copyOfRange(0, at) + out.copyOfRange(minOf(out.size, at + 1 + random.nextInt(16)), out.size)
                4 -> out + out.copyOfRange(at, out.size)
                else -> out.copyOfRange(0, at) + TOKENS[random.nextInt(TOKENS.size)].encodeToByteArray() + out.copyOfRange(at, out.size)
            }
        }
        return out
    }

    private val TOKENS = listOf(
        "\"", "\\", "{", "}", "[", "]", ":", ",", "null", "true", "-1", "9223372036854775808", "1e999", "\\ud800",
        "\u0000", "‮", "..", "/", "//", "@", "%00", "#", "?", "\n", "=", ";", "😀", "https://", "{{{{{{{{{{{{",
    )
}
