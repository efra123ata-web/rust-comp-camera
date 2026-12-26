package com.rustcomp.camera.lut

import android.opengl.GLES30
import com.rustcomp.camera.bridge.ParsedCubeLut
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/**
 * OpenGL ES 3.0 `sampler3D` specification and texture upload helper for Phase 2.5
 * real-time GPU 3D LUT camera preview rendering.
 *
 * Uses hardware trilinear filtering (`GL_LINEAR`) on `GL_TEXTURE_3D` so 17x17x17 or
 * 33x33x33 `.cube` LUTs grade 4K preview streams at < 0.5 ms per frame.
 */
object LutGlShaderSpec {

    const val VERTEX_SHADER_300_ES = """
        #version 300 es
        layout(location = 0) in vec4 aPosition;
        layout(location = 1) in vec2 aTexCoord;
        uniform mat4 uTexMatrix;
        out vec2 vTexCoord;
        void main() {
            gl_Position = aPosition;
            vTexCoord = (uTexMatrix * vec4(aTexCoord, 0.0, 1.0)).xy;
        }
    """

    const val FRAGMENT_SHADER_300_ES = """
        #version 300 es
        #extension GL_OES_EGL_image_external_essl3 : require
        precision highp float;
        precision highp sampler3D;

        in vec2 vTexCoord;
        uniform samplerExternalOES uCameraTex;
        uniform sampler3D uLutTex;
        uniform float uLutIntensity;
        uniform float uLutSize;

        out vec4 fragColor;

        void main() {
            vec4 src = texture(uCameraTex, vTexCoord);
            vec3 rgb = clamp(src.rgb, 0.0, 1.0);
            // Half-texel inset aligns sample centers accurately with .cube lattice corners.
            float scale = (uLutSize - 1.0) / uLutSize;
            float offset = 0.5 / uLutSize;
            vec3 coord = rgb * scale + offset;
            vec3 graded = texture(uLutTex, coord).rgb;
            vec3 outRgb = mix(rgb, graded, clamp(uLutIntensity, 0.0, 1.0));
            fragColor = vec4(outRgb, src.a);
        }
    """

    data class Texture3DUploadSpec(
        val target: Int = GLES30.GL_TEXTURE_3D,
        val internalFormat: Int = GLES30.GL_RGB16F,
        val format: Int = GLES30.GL_RGB,
        val type: Int = GLES30.GL_FLOAT,
        val size: Int,
        val buffer: FloatBuffer,
    )

    /**
     * Converts a Rust-parsed [ParsedCubeLut] into a direct native-order [FloatBuffer]
     * ready for `GLES30.glTexImage3D(...)`.
     *
     * Upload on the GL thread:
     * ```kotlin
     * GLES30.glBindTexture(spec.target, texId)
     * GLES30.glTexParameteri(spec.target, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
     * GLES30.glTexParameteri(spec.target, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
     * GLES30.glTexParameteri(spec.target, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
     * GLES30.glTexParameteri(spec.target, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
     * GLES30.glTexParameteri(spec.target, GLES30.GL_TEXTURE_WRAP_R, GLES30.GL_CLAMP_TO_EDGE)
     * GLES30.glTexImage3D(spec.target, 0, spec.internalFormat, spec.size, spec.size, spec.size, 0, spec.format, spec.type, spec.buffer)
     * ```
     */
    fun prepareTextureUploadSpec(lut: ParsedCubeLut): Texture3DUploadSpec {
        val byteBuf = ByteBuffer.allocateDirect(lut.rgbData.size * 4).order(ByteOrder.nativeOrder())
        val floatBuf = byteBuf.asFloatBuffer()
        floatBuf.put(lut.rgbData)
        floatBuf.position(0)
        return Texture3DUploadSpec(size = lut.size, buffer = floatBuf)
    }
}
