package com.example.canonlutsync

import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

data class Lut3DData(
    val size: Int,
    val buffer: FloatBuffer,
)

object CubeLutParser {
    fun parse(inputStream: InputStream): Lut3DData {
        var lutSize = 33
        val rgbValues = ArrayList<Float>()
        val ws = "\\s+".toRegex()

        inputStream.bufferedReader().useLines { lines ->
            for (rawLine in lines) {
                val line = rawLine.trim()
                if (line.isEmpty() || line.startsWith("#")) continue
                if (line.startsWith("TITLE") ||
                    line.startsWith("DOMAIN_") ||
                    line.startsWith("LUT_1D_") ||
                    line.startsWith("LUT_3D_INPUT_RANGE")
                ) continue

                if (line.startsWith("LUT_3D_SIZE")) {
                    val parts = line.split(ws)
                    require(parts.size >= 2) { "LUT_3D_SIZE 行格式无效" }
                    lutSize = parts[1].toIntOrNull() ?: throw IllegalArgumentException("LUT_3D_SIZE 不是整数")
                    require(lutSize in 2..128) { "LUT 尺寸超出支持范围（2..128）：$lutSize" }
                    continue
                }

                val parts = line.split(ws)
                if (parts.size >= 3) {
                    val r = parts[0].toFloatOrNull() ?: continue
                    val g = parts[1].toFloatOrNull() ?: continue
                    val b = parts[2].toFloatOrNull() ?: continue
                    rgbValues.add(r)
                    rgbValues.add(g)
                    rgbValues.add(b)
                }
            }
        }

        val expected = lutSize * lutSize * lutSize * 3
        require(rgbValues.size == expected) {
            ".cube 数据不完整：期望 $expected 个浮点数，实际 ${rgbValues.size} 个（size=$lutSize）"
        }

        val floatBuffer = ByteBuffer.allocateDirect(expected * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
        for (v in rgbValues) floatBuffer.put(v)
        floatBuffer.position(0)
        return Lut3DData(lutSize, floatBuffer)
    }
}
