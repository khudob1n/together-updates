package together.chat

import android.content.Context
import android.opengl.GLES20
import androidx.annotation.OptIn
import androidx.media3.common.util.GlProgram
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.BaseGlShaderProgram
import androidx.media3.effect.GlEffect

@OptIn(UnstableApi::class)
internal class AndroidVideoNoteCircles(private val twoCameraInputs: Boolean) : GlEffect {
    override fun toGlShaderProgram(context: Context, useHdr: Boolean): BaseGlShaderProgram =
        object : BaseGlShaderProgram(useHdr, 1) {
            private val program = GlProgram(VertexShader, FragmentShader)

            init {
                program.setBufferAttribute("aPosition", floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f), 2)
                program.setFloatsUniform("uMain", MainVideoNoteCircle.shaderCoordinates())
                program.setFloatsUniform("uSecondary", SecondaryVideoNoteCircle.shaderCoordinates())
                program.setIntUniform("uTwoInputs", if (twoCameraInputs) 1 else 0)
            }

            override fun configure(inputWidth: Int, inputHeight: Int): Size {
                val aspect = inputWidth.toFloat() / inputHeight
                program.setFloatsUniform("uSquareScale", floatArrayOf(maxOf(aspect, 1f), maxOf(1f / aspect, 1f)))
                return Size(inputWidth, inputHeight)
            }

            override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
                program.use()
                program.setSamplerTexIdUniform("uImage", inputTexId, 0)
                program.bindAttributesAndUniforms()
                GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            }

            override fun release() {
                try {
                    program.delete()
                } finally {
                    super.release()
                }
            }
        }
}

private fun VideoNoteCircle.shaderCoordinates() = floatArrayOf(x, 1f - y, radius)

private const val VertexShader = """
attribute vec2 aPosition;
varying vec2 vUv;
void main() {
    gl_Position = vec4(aPosition, 0.0, 1.0);
    vUv = aPosition * 0.5 + 0.5;
}
"""

// CameraX packs the primary feed into the left half and the secondary feed into the right.
private const val FragmentShader = """
precision mediump float;
uniform sampler2D uImage;
uniform vec2 uSquareScale;
uniform vec3 uMain;
uniform vec3 uSecondary;
uniform int uTwoInputs;
varying vec2 vUv;

vec3 sampleFrame(vec2 uv) {
    return texture2D(uImage, clamp(uv, vec2(0.0), vec2(1.0))).rgb;
}

vec3 blurredFrame(vec2 uv) {
    vec2 position = (uv - 0.5) * uSquareScale;
    vec3 pixel = vec3(0.0);
    float totalWeight = 0.0;
    // Interpolate a coarse grid so no sharp detail from the camera reaches the inset.
    for (int row = -3; row <= 3; row++) {
        for (int column = -3; column <= 3; column++) {
            vec2 point = vec2(float(column), float(row)) / 7.0;
            vec2 delta = position - point;
            float weight = max(1.0 - 4.0 * dot(delta, delta), 0.0);
            weight *= weight;
            pixel += weight * sampleFrame(0.5 + point / uSquareScale);
            totalWeight += weight;
        }
    }
    return pixel / totalWeight;
}

vec4 circle(vec2 square, vec3 geometry, float slot) {
    vec2 delta = square - geometry.xy;
    vec2 normalized = delta / geometry.z;
    vec2 squared = normalized * normalized;
    float opacity = 1.0 - smoothstep(0.975, 1.0, dot(squared, squared));
    if (opacity <= 0.0) return vec4(0.0);
    vec2 sampleUv = vec2(0.5) + delta / (2.0 * geometry.z * uSquareScale);
    if (uTwoInputs == 1) {
        sampleUv.x = (clamp(sampleUv.x, 0.004, 0.996) + slot) * 0.5;
    } else if (slot > 0.0) {
        return vec4(blurredFrame(sampleUv), opacity);
    }
    return vec4(sampleFrame(sampleUv), opacity);
}

void main() {
    vec2 square = (vUv - 0.5) * uSquareScale + 0.5;
    vec4 primary = circle(square, uMain, 0.0);
    vec4 secondary = circle(square, uSecondary, 1.0);
    gl_FragColor = vec4(mix(primary.rgb * primary.a, secondary.rgb, secondary.a), 1.0);
}
"""
