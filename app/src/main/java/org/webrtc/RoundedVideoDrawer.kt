package org.webrtc

import android.opengl.GLES20

/**
 * Video drawer whose corners are transparent, so a translucent SurfaceView shows rounded corners
 * (SurfaceView ignores view outline clipping). Lives in org.webrtc because GlGenericDrawer is package-private.
 */
fun roundedVideoDrawer(radiusPx: Float): RendererCommon.GlDrawer {
    var size = -1
    var radius = -1
    val shader = """
        uniform vec2 u_size;
        uniform float u_radius;
        void main() {
          vec2 q = abs(gl_FragCoord.xy - u_size * 0.5) - (u_size * 0.5 - vec2(u_radius));
          float alpha = clamp(u_radius - length(max(q, 0.0)) + 0.5, 0.0, 1.0);
          gl_FragColor = vec4(sample(tc).rgb, 1.0) * alpha;
        }
    """.trimIndent()
    return GlGenericDrawer(shader, object : GlGenericDrawer.ShaderCallbacks {
        override fun onNewShader(glShader: GlShader) {
            size = glShader.getUniformLocation("u_size")
            radius = glShader.getUniformLocation("u_radius")
        }
        override fun onPrepareShader(glShader: GlShader, texMatrix: FloatArray, frameWidth: Int, frameHeight: Int,
                                     viewportWidth: Int, viewportHeight: Int) {
            GLES20.glUniform2f(size, viewportWidth.toFloat(), viewportHeight.toFloat())
            GLES20.glUniform1f(radius, radiusPx)
        }
    })
}
