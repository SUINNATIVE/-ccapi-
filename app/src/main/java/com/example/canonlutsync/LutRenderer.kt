package com.example.canonlutsync

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.opengl.GLES20
import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.opengl.GLUtils
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

class LutRenderer(
    private val context: Context,
    private val onExportReady: (Bitmap) -> Unit,
) : GLSurfaceView.Renderer {

    @Volatile var lutIntensity = 0.85f
    @Volatile var exposure = 0.0f
    @Volatile var contrast = 1.0f
    @Volatile var saturation = 1.0f
    @Volatile var smoothSkin = 0.0f

    private var pendingPhotoFile: File? = null
    private var pendingLutData: Lut3DData? = null
    private var exportRequested = false

    private var programId = 0
    private var imageTexId = 0
    private var lutTexId = 0
    private var hasLut = 0
    private var imageWidth = 1
    private var imageHeight = 1
    private var surfaceWidth = 1
    private var surfaceHeight = 1

    private val quadVertices: FloatBuffer = ByteBuffer.allocateDirect(4 * 4 * 4)
        .order(ByteOrder.nativeOrder())
        .asFloatBuffer()
        .put(
            floatArrayOf(
                -1f, -1f, 0f, 1f,
                 1f, -1f, 1f, 1f,
                -1f,  1f, 0f, 0f,
                 1f,  1f, 1f, 0f,
            )
        ).apply { position(0) }

    fun setPhoto(file: File) { pendingPhotoFile = file }
    fun setLut(data: Lut3DData) { pendingLutData = data }
    fun requestExport() { exportRequested = true }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        GLES30.glClearColor(0.08f, 0.08f, 0.08f, 1f)
        val vertSource = """
            #version 300 es
            layout(location = 0) in vec2 aPos;
            layout(location = 1) in vec2 aTexCoord;
            out vec2 vTexCoord;
            void main() {
                vTexCoord = aTexCoord;
                gl_Position = vec4(aPos, 0.0, 1.0);
            }
        """.trimIndent()
        val fragSource = context.resources.openRawResource(R.raw.lut_frag)
            .bufferedReader().use { it.readText() }
        programId = buildProgram(vertSource, fragSource)
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        surfaceWidth = width.coerceAtLeast(1)
        surfaceHeight = height.coerceAtLeast(1)
    }

    override fun onDrawFrame(gl: GL10?) {
        pendingPhotoFile?.let { file ->
            pendingPhotoFile = null
            BitmapFactory.decodeFile(file.absolutePath)?.let { bmp ->
                imageWidth = bmp.width
                imageHeight = bmp.height
                imageTexId = upload2DTexture(bmp, imageTexId)
                bmp.recycle()
            }
        }

        pendingLutData?.let { lut ->
            pendingLutData = null
            lutTexId = upload3DLutTexture(lut, lutTexId)
            hasLut = 1
        }

        GLES30.glViewport(0, 0, surfaceWidth, surfaceHeight)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
        if (imageTexId == 0) return

        // Letterbox preview so aspect ratio matches the source photo.
        val scale = minOf(surfaceWidth.toFloat() / imageWidth, surfaceHeight.toFloat() / imageHeight)
        val drawW = (imageWidth * scale).toInt().coerceAtLeast(1)
        val drawH = (imageHeight * scale).toInt().coerceAtLeast(1)
        GLES30.glViewport(
            (surfaceWidth - drawW) / 2,
            (surfaceHeight - drawH) / 2,
            drawW,
            drawH,
        )
        drawScene()

        if (exportRequested) {
            exportRequested = false
            exportFullResolution()
        }
    }

    private fun drawScene() {
        GLES30.glUseProgram(programId)
        quadVertices.position(0)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 16, quadVertices)
        quadVertices.position(2)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(1, 2, GLES30.GL_FLOAT, false, 16, quadVertices)

        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, imageTexId)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(programId, "uInputTexture"), 0)

        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, if (lutTexId == 0) 0 else lutTexId)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(programId, "uLutTexture"), 1)

        GLES30.glUniform1i(GLES30.glGetUniformLocation(programId, "uHasLut"), if (lutTexId == 0) 0 else hasLut)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(programId, "uLutIntensity"), lutIntensity)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(programId, "uExposure"), exposure)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(programId, "uContrast"), contrast)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(programId, "uSaturation"), saturation)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(programId, "uSmoothSkin"), smoothSkin)
        GLES30.glUniform2f(GLES30.glGetUniformLocation(programId, "uTexelSize"), 1f / imageWidth, 1f / imageHeight)

        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
    }

    /** Render to an offscreen FBO at original photo resolution, then read pixels back. */
    private fun exportFullResolution() {
        val fbo = IntArray(1)
        val fboTex = IntArray(1)
        GLES30.glGenFramebuffers(1, fbo, 0)
        GLES30.glGenTextures(1, fboTex, 0)
        try {
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, fboTex[0])
            GLES30.glTexImage2D(
                GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8,
                imageWidth, imageHeight, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null,
            )
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo[0])
            GLES30.glFramebufferTexture2D(
                GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0,
                GLES30.GL_TEXTURE_2D, fboTex[0], 0,
            )
            if (GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER) != GLES30.GL_FRAMEBUFFER_COMPLETE) {
                throw IllegalStateException("无法创建离屏导出帧缓冲")
            }

            GLES30.glViewport(0, 0, imageWidth, imageHeight)
            drawScene()

            val pixels = ByteBuffer.allocateDirect(imageWidth * imageHeight * 4)
            GLES30.glReadPixels(0, 0, imageWidth, imageHeight, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, pixels)
            pixels.rewind()
            val raw = Bitmap.createBitmap(imageWidth, imageHeight, Bitmap.Config.ARGB_8888)
            raw.copyPixelsFromBuffer(pixels)
            val flipped = Bitmap.createBitmap(
                raw, 0, 0, imageWidth, imageHeight,
                Matrix().apply { postScale(1f, -1f) }, true,
            )
            raw.recycle()
            onExportReady(flipped)
        } finally {
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
            GLES30.glDeleteFramebuffers(1, fbo, 0)
            GLES30.glDeleteTextures(1, fboTex, 0)
            GLES30.glViewport(0, 0, surfaceWidth, surfaceHeight)
        }
    }

    private fun upload2DTexture(bitmap: Bitmap, existingId: Int): Int {
        val ids = IntArray(1)
        if (existingId == 0) GLES30.glGenTextures(1, ids, 0) else ids[0] = existingId
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, ids[0])
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, bitmap, 0)
        return ids[0]
    }

    private fun upload3DLutTexture(lutData: Lut3DData, existingId: Int): Int {
        val ids = IntArray(1)
        if (existingId == 0) GLES30.glGenTextures(1, ids, 0) else ids[0] = existingId
        GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, ids[0])
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_R, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexImage3D(
            GLES30.GL_TEXTURE_3D, 0, GLES30.GL_RGB16F,
            lutData.size, lutData.size, lutData.size, 0,
            GLES30.GL_RGB, GLES30.GL_FLOAT, lutData.buffer,
        )
        return ids[0]
    }

    private fun buildProgram(vertSrc: String, fragSrc: String): Int {
        val vShader = compileShader(GLES30.GL_VERTEX_SHADER, vertSrc)
        val fShader = compileShader(GLES30.GL_FRAGMENT_SHADER, fragSrc)
        return GLES30.glCreateProgram().also { prog ->
            GLES30.glAttachShader(prog, vShader)
            GLES30.glAttachShader(prog, fShader)
            GLES30.glLinkProgram(prog)
            val status = IntArray(1)
            GLES30.glGetProgramiv(prog, GLES20.GL_LINK_STATUS, status, 0)
            if (status[0] == 0) throw IllegalStateException("着色器链接失败：${GLES30.glGetProgramInfoLog(prog)}")
            GLES30.glDeleteShader(vShader)
            GLES30.glDeleteShader(fShader)
        }
    }

    private fun compileShader(type: Int, src: String): Int {
        return GLES30.glCreateShader(type).also { shader ->
            GLES30.glShaderSource(shader, src)
            GLES30.glCompileShader(shader)
            val status = IntArray(1)
            GLES30.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, status, 0)
            if (status[0] == 0) throw IllegalStateException("着色器编译失败：${GLES30.glGetShaderInfoLog(shader)}")
        }
    }
}
