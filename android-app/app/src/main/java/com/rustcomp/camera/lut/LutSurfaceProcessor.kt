package com.rustcomp.camera.lut

import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES30
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.view.Surface
import androidx.camera.core.CameraEffect
import androidx.camera.core.SurfaceOutput
import androidx.camera.core.SurfaceProcessor
import androidx.camera.core.SurfaceRequest
import androidx.core.util.Consumer
import com.rustcomp.camera.bridge.ParsedCubeLut
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.Executor

/**
 * CameraX [CameraEffect] wrapper routing [CameraEffect.PREVIEW] through [LutSurfaceProcessor].
 */
class LutPreviewEffect(
    executor: Executor,
    processor: LutSurfaceProcessor,
    errorListener: Consumer<Throwable>,
) : CameraEffect(PREVIEW, executor, processor, errorListener)

/**
 * Real-time OpenGL ES 3.0 `sampler3D` LUT processor implementing CameraX [SurfaceProcessor].
 *
 * Maintains a single dedicated GL thread with an EGL 1.4 + GLES 3.0 context, a pre-bound
 * identity 2x2x2 3D LUT fallback, and automatic `GL_RGB16F` -> `GL_RGB8` texture upload
 * fallback so preview never turns black on restrictive mobile GPU drivers.
 */
class LutSurfaceProcessor : SurfaceProcessor, SurfaceTexture.OnFrameAvailableListener {

    private val glThread = HandlerThread("LutGlThread").apply { start() }
    val glHandler = Handler(glThread.looper)
    val glExecutor = Executor { command ->
        if (Thread.currentThread() == glThread) {
            command.run()
        } else {
            glHandler.post(command)
        }
    }

    private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
    private var eglConfig: EGLConfig? = null
    private var pbufferSurface: EGLSurface = EGL14.EGL_NO_SURFACE

    private var programId = 0
    private var cameraTexId = 0
    private var lutTexId = 0
    private var uTexMatrixLoc = -1
    private var uCameraTexLoc = -1
    private var uLutTexLoc = -1
    private var uLutIntensityLoc = -1
    private var uLutSizeLoc = -1

    private var inputSurfaceTexture: SurfaceTexture? = null
    private var inputSurface: Surface? = null
    private val outputSurfaces = LinkedHashMap<SurfaceOutput, EGLSurface>()

    private val rawMatrix = FloatArray(16)
    private val finalMatrix = FloatArray(16)
    private val quadPosBuf: FloatBuffer = makeFloatBuffer(
        floatArrayOf(
            -1f, -1f,
            1f, -1f,
            -1f, 1f,
            1f, 1f,
        )
    )
    private val quadTexBuf: FloatBuffer = makeFloatBuffer(
        floatArrayOf(
            0f, 0f,
            1f, 0f,
            0f, 1f,
            1f, 1f,
        )
    )

    @Volatile
    private var lutEnabled: Boolean = false

    @Volatile
    private var lutIntensity: Float = 1.0f

    @Volatile
    private var activeLutSize: Float = 2.0f

    @Volatile
    private var isReleased: Boolean = false

    private var pendingLut: ParsedCubeLut? = null
    private var firstFrameLogged = false

    init {
        glExecutor.execute { initGlSafely() }
    }

    fun updateLut(lut: ParsedCubeLut?) {
        glExecutor.execute {
            if (isReleased) return@execute
            if (programId == 0) {
                pendingLut = lut
                return@execute
            }
            if (lut != null) {
                uploadLutTexture(lut)
            } else {
                uploadIdentityLutTexture()
            }
        }
    }

    fun setLutEnabled(enabled: Boolean) {
        lutEnabled = enabled
    }

    fun setLutIntensity(intensity: Float) {
        lutIntensity = intensity.coerceIn(0f, 1f)
    }

    override fun onInputSurface(request: SurfaceRequest) {
        if (isReleased) {
            request.willNotProvideSurface()
            return
        }
        glExecutor.execute {
            if (isReleased || programId == 0) {
                request.willNotProvideSurface()
                return@execute
            }
            // Cleanly recycle any previous input surface (e.g. lens switch).
            inputSurface?.release()
            inputSurfaceTexture?.setOnFrameAvailableListener(null)
            inputSurfaceTexture?.release()

            val size = request.resolution
            val st = SurfaceTexture(cameraTexId).apply {
                setDefaultBufferSize(size.width, size.height)
                setOnFrameAvailableListener(this@LutSurfaceProcessor, glHandler)
            }
            val surface = Surface(st)
            inputSurfaceTexture = st
            inputSurface = surface
            Log.i(TAG, "Input surface provided (${size.width}x${size.height})")

            request.provideSurface(surface, glExecutor) {
                st.setOnFrameAvailableListener(null)
                if (inputSurfaceTexture === st) {
                    inputSurfaceTexture = null
                }
                if (inputSurface === surface) {
                    inputSurface = null
                }
                surface.release()
                st.release()
            }
        }
    }

    override fun onOutputSurface(surfaceOutput: SurfaceOutput) {
        if (isReleased) {
            surfaceOutput.close()
            return
        }
        glExecutor.execute {
            if (isReleased || eglDisplay == EGL14.EGL_NO_DISPLAY) {
                surfaceOutput.close()
                return@execute
            }
            val surface = surfaceOutput.getSurface(glExecutor) { event ->
                if (event.eventCode == SurfaceOutput.Event.EVENT_REQUEST_CLOSE) {
                    val eglSurf = outputSurfaces.remove(surfaceOutput)
                    if (eglSurf != null && eglSurf != EGL14.EGL_NO_SURFACE) {
                        EGL14.eglDestroySurface(eglDisplay, eglSurf)
                    }
                    surfaceOutput.close()
                }
            }
            val eglSurf = createWindowSurface(surface)
            if (eglSurf != EGL14.EGL_NO_SURFACE) {
                outputSurfaces[surfaceOutput] = eglSurf
                Log.i(TAG, "Output surface attached (${surfaceOutput.size.width}x${surfaceOutput.size.height})")
            } else {
                Log.e(TAG, "Failed to create EGLWindowSurface for SurfaceOutput")
                surfaceOutput.close()
            }
        }
    }

    override fun onFrameAvailable(surfaceTexture: SurfaceTexture) {
        if (isReleased || eglDisplay == EGL14.EGL_NO_DISPLAY || programId == 0) return
        if (!makeCurrent(pbufferSurface)) return
        try {
            surfaceTexture.updateTexImage()
        } catch (t: Throwable) {
            Log.w(TAG, "updateTexImage failed", t)
            return
        }
        surfaceTexture.getTransformMatrix(rawMatrix)

        if (outputSurfaces.isEmpty()) return

        val effectiveIntensity = if (lutEnabled) lutIntensity.coerceIn(0f, 1f) else 0f
        val iter = outputSurfaces.entries.iterator()
        while (iter.hasNext()) {
            val (surfaceOutput, eglSurface) = iter.next()
            if (!makeCurrent(eglSurface)) {
                Log.w(TAG, "Failed to make output EGLSurface current")
                continue
            }
            surfaceOutput.updateTransformMatrix(finalMatrix, rawMatrix)

            val outW = surfaceOutput.size.width
            val outH = surfaceOutput.size.height
            GLES30.glViewport(0, 0, outW, outH)
            GLES30.glClearColor(0f, 0f, 0f, 1f)
            GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)

            GLES30.glUseProgram(programId)
            GLES30.glUniformMatrix4fv(uTexMatrixLoc, 1, false, finalMatrix, 0)
            GLES30.glUniform1f(uLutIntensityLoc, effectiveIntensity)
            GLES30.glUniform1f(uLutSizeLoc, activeLutSize)

            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, cameraTexId)
            GLES30.glUniform1i(uCameraTexLoc, 0)

            GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, lutTexId)
            GLES30.glUniform1i(uLutTexLoc, 1)

            GLES30.glEnableVertexAttribArray(0)
            GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 0, quadPosBuf)
            GLES30.glEnableVertexAttribArray(1)
            GLES30.glVertexAttribPointer(1, 2, GLES30.GL_FLOAT, false, 0, quadTexBuf)

            GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)

            GLES30.glDisableVertexAttribArray(0)
            GLES30.glDisableVertexAttribArray(1)

            EGL14.eglSwapBuffers(eglDisplay, eglSurface)
            if (!firstFrameLogged) {
                firstFrameLogged = true
                Log.i(TAG, "First GLES 3.0 LUT preview frame rendered (${outW}x${outH}, lutSize=${activeLutSize.toInt()}, intensity=$effectiveIntensity)")
            }
        }
    }

    fun release() {
        if (isReleased) return
        isReleased = true
        glExecutor.execute {
            outputSurfaces.entries.forEach { (out, eglSurf) ->
                if (eglSurf != EGL14.EGL_NO_SURFACE && eglDisplay != EGL14.EGL_NO_DISPLAY) {
                    EGL14.eglDestroySurface(eglDisplay, eglSurf)
                }
                out.close()
            }
            outputSurfaces.clear()

            inputSurface?.release()
            inputSurface = null
            inputSurfaceTexture?.setOnFrameAvailableListener(null)
            inputSurfaceTexture?.release()
            inputSurfaceTexture = null

            if (eglDisplay != EGL14.EGL_NO_DISPLAY) {
                if (pbufferSurface != EGL14.EGL_NO_SURFACE) {
                    makeCurrent(pbufferSurface)
                }
                if (cameraTexId != 0) {
                    GLES30.glDeleteTextures(1, intArrayOf(cameraTexId), 0)
                    cameraTexId = 0
                }
                if (lutTexId != 0) {
                    GLES30.glDeleteTextures(1, intArrayOf(lutTexId), 0)
                    lutTexId = 0
                }
                if (programId != 0) {
                    GLES30.glDeleteProgram(programId)
                    programId = 0
                }
                EGL14.eglMakeCurrent(
                    eglDisplay,
                    EGL14.EGL_NO_SURFACE,
                    EGL14.EGL_NO_SURFACE,
                    EGL14.EGL_NO_CONTEXT,
                )
                if (pbufferSurface != EGL14.EGL_NO_SURFACE) {
                    EGL14.eglDestroySurface(eglDisplay, pbufferSurface)
                    pbufferSurface = EGL14.EGL_NO_SURFACE
                }
                if (eglContext != EGL14.EGL_NO_CONTEXT) {
                    EGL14.eglDestroyContext(eglDisplay, eglContext)
                    eglContext = EGL14.EGL_NO_CONTEXT
                }
                EGL14.eglTerminate(eglDisplay)
                eglDisplay = EGL14.EGL_NO_DISPLAY
            }
            Log.i(TAG, "LutSurfaceProcessor released cleanly")
            glThread.quitSafely()
        }
    }

    private fun initGlSafely() {
        runCatching {
            initEgl30()
            initProgramAndTextures()
            uploadIdentityLutTexture()
            pendingLut?.let {
                uploadLutTexture(it)
                pendingLut = null
            }
        }.onFailure { err ->
            Log.e(TAG, "Failed to initialize EGL/GLES 3.0 LUT pipeline", err)
        }
    }

    private fun initEgl30() {
        eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        check(eglDisplay != EGL14.EGL_NO_DISPLAY) { "eglGetDisplay failed" }

        val version = IntArray(2)
        check(EGL14.eglInitialize(eglDisplay, version, 0, version, 1)) { "eglInitialize failed" }

        val configAttribs = intArrayOf(
            EGL14.EGL_RED_SIZE, 8,
            EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGLExt.EGL_OPENGL_ES3_BIT_KHR,
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT or EGL14.EGL_PBUFFER_BIT,
            EGL14.EGL_NONE,
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val numConfigs = IntArray(1)
        check(EGL14.eglChooseConfig(eglDisplay, configAttribs, 0, configs, 0, 1, numConfigs, 0) && numConfigs[0] > 0) {
            "eglChooseConfig GLES3 failed"
        }
        eglConfig = configs[0]

        val contextAttribs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE)
        eglContext = EGL14.eglCreateContext(eglDisplay, eglConfig, EGL14.EGL_NO_CONTEXT, contextAttribs, 0)
        check(eglContext != EGL14.EGL_NO_CONTEXT) { "eglCreateContext GLES3 failed" }

        val pbufAttribs = intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE)
        pbufferSurface = EGL14.eglCreatePbufferSurface(eglDisplay, eglConfig, pbufAttribs, 0)
        check(pbufferSurface != EGL14.EGL_NO_SURFACE) { "eglCreatePbufferSurface failed" }
        check(makeCurrent(pbufferSurface)) { "eglMakeCurrent(pbuffer) failed" }

        val glVendor = GLES30.glGetString(GLES30.GL_RENDERER) ?: "unknown"
        val glVer = GLES30.glGetString(GLES30.GL_VERSION) ?: "unknown"
        Log.i(TAG, "EGL ${version[0]}.${version[1]} + GLES 3.0 initialized: $glVer | $glVendor")
    }

    private fun initProgramAndTextures() {
        val vs = compileShader(GLES30.GL_VERTEX_SHADER, LutGlShaderSpec.VERTEX_SHADER_300_ES)
        val fs = compileShader(GLES30.GL_FRAGMENT_SHADER, LutGlShaderSpec.FRAGMENT_SHADER_300_ES)
        val prog = GLES30.glCreateProgram()
        GLES30.glAttachShader(prog, vs)
        GLES30.glAttachShader(prog, fs)
        GLES30.glLinkProgram(prog)
        val linkStatus = IntArray(1)
        GLES30.glGetProgramiv(prog, GLES30.GL_LINK_STATUS, linkStatus, 0)
        if (linkStatus[0] == 0) {
            val info = GLES30.glGetProgramInfoLog(prog)
            GLES30.glDeleteProgram(prog)
            error("GL program link failed: $info")
        }
        GLES30.glDeleteShader(vs)
        GLES30.glDeleteShader(fs)
        programId = prog

        uTexMatrixLoc = GLES30.glGetUniformLocation(programId, "uTexMatrix")
        uCameraTexLoc = GLES30.glGetUniformLocation(programId, "uCameraTex")
        uLutTexLoc = GLES30.glGetUniformLocation(programId, "uLutTex")
        uLutIntensityLoc = GLES30.glGetUniformLocation(programId, "uLutIntensity")
        uLutSizeLoc = GLES30.glGetUniformLocation(programId, "uLutSize")

        val texIds = IntArray(2)
        GLES30.glGenTextures(2, texIds, 0)
        cameraTexId = texIds[0]
        lutTexId = texIds[1]

        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, cameraTexId)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)

        GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, lutTexId)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_R, GLES30.GL_CLAMP_TO_EDGE)

        Log.i(TAG, "GLES 3.0 shaders compiled & linked cleanly (program=$programId)")
    }

    private fun uploadIdentityLutTexture() {
        val data = FloatArray(2 * 2 * 2 * 3)
        var idx = 0
        for (b in 0..1) {
            for (g in 0..1) {
                for (r in 0..1) {
                    data[idx++] = r.toFloat()
                    data[idx++] = g.toFloat()
                    data[idx++] = b.toFloat()
                }
            }
        }
        uploadLutTexture(ParsedCubeLut(name = "Identity", size = 2, rgbData = data))
    }

    private fun uploadLutTexture(lut: ParsedCubeLut) {
        if (!makeCurrent(pbufferSurface)) return
        // Drain stale GL errors before probing GL_RGB16F upload.
        while (GLES30.glGetError() != GLES30.GL_NO_ERROR) {
            // drain
        }

        val spec = LutGlShaderSpec.prepareTextureUploadSpec(lut)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, lutTexId)
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1)
        GLES30.glTexImage3D(
            spec.target,
            0,
            spec.internalFormat,
            spec.size,
            spec.size,
            spec.size,
            0,
            spec.format,
            spec.type,
            spec.buffer,
        )
        val err = GLES30.glGetError()
        if (err == GLES30.GL_NO_ERROR) {
            activeLutSize = lut.size.toFloat()
            Log.i(TAG, "Uploaded 3D LUT '${lut.name}' (${lut.size}^3) as GL_RGB16F")
            return
        }

        // Fallback to GL_RGB8 unsigned bytes for drivers rejecting GL_RGB16F float upload.
        Log.w(TAG, "GL_RGB16F 3D LUT upload returned err=0x${err.toString(16)}; falling back to GL_RGB8")
        val u8Buf = ByteBuffer.allocateDirect(lut.rgbData.size).order(ByteOrder.nativeOrder())
        for (v in lut.rgbData) {
            u8Buf.put(((v.coerceIn(0f, 1f) * 255f) + 0.5f).toInt().toByte())
        }
        u8Buf.position(0)
        GLES30.glTexImage3D(
            GLES30.GL_TEXTURE_3D,
            0,
            GLES30.GL_RGB8,
            lut.size,
            lut.size,
            lut.size,
            0,
            GLES30.GL_RGB,
            GLES30.GL_UNSIGNED_BYTE,
            u8Buf,
        )
        val fbErr = GLES30.glGetError()
        if (fbErr == GLES30.GL_NO_ERROR) {
            activeLutSize = lut.size.toFloat()
            Log.i(TAG, "Uploaded 3D LUT '${lut.name}' (${lut.size}^3) via GL_RGB8 fallback")
        } else {
            Log.e(TAG, "GL_RGB8 fallback 3D LUT upload failed: err=0x${fbErr.toString(16)}")
        }
    }

    private fun createWindowSurface(surface: Surface): EGLSurface {
        val attribs = intArrayOf(EGL14.EGL_NONE)
        return EGL14.eglCreateWindowSurface(eglDisplay, eglConfig, surface, attribs, 0)
    }

    private fun makeCurrent(surface: EGLSurface): Boolean {
        if (eglDisplay == EGL14.EGL_NO_DISPLAY || eglContext == EGL14.EGL_NO_CONTEXT || surface == EGL14.EGL_NO_SURFACE) {
            return false
        }
        return EGL14.eglMakeCurrent(eglDisplay, surface, surface, eglContext)
    }

    private fun compileShader(type: Int, src: String): Int {
        val shader = GLES30.glCreateShader(type)
        GLES30.glShaderSource(shader, src.trimIndent())
        GLES30.glCompileShader(shader)
        val status = IntArray(1)
        GLES30.glGetShaderiv(shader, GLES30.GL_COMPILE_STATUS, status, 0)
        if (status[0] == 0) {
            val info = GLES30.glGetShaderInfoLog(shader)
            GLES30.glDeleteShader(shader)
            error("Shader compile failed (type=$type): $info")
        }
        return shader
    }

    private fun makeFloatBuffer(values: FloatArray): FloatBuffer =
        ByteBuffer.allocateDirect(values.size * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .apply {
                put(values)
                position(0)
            }

    companion object {
        private const val TAG = "LutSurfaceProcessor"
    }
}
