package com.amstudio.app

import android.opengl.GLES20

object GlShaders {
    const val QUAD_VERT = """
        attribute vec2 aPos;
        attribute vec2 aUv;
        varying vec2 vUv;
        void main() {
            vUv = aUv;
            gl_Position = vec4(aPos, 0.0, 1.0);
        }
    """

    const val TRANSFORM_VERT = """
        attribute vec2 aPos;
        attribute vec2 aUv;
        uniform mat4 uMvp;
        varying vec2 vUv;
        void main() {
            vUv = aUv;
            gl_Position = uMvp * vec4(aPos, 0.0, 1.0);
        }
    """

    const val TEXTURE_FRAG = """
        precision mediump float;
        uniform sampler2D uTex;
        uniform float uOpacity;
        varying vec2 vUv;
        void main() {
            vec4 c = texture2D(uTex, vUv);
            gl_FragColor = vec4(c.rgb * uOpacity, c.a * uOpacity);
        }
    """

    const val SHAPE_FRAG = """
        precision mediump float;
        uniform vec4 uColor;
        uniform int uShape;
        uniform float uCorner;
        uniform vec2 uSize;
        varying vec2 vUv;
        void main() {
            vec2 p = (vUv - 0.5) * uSize;
            vec2 halfSize = uSize * 0.5;
            float alpha = 1.0;
            if (uShape == 1) {
                vec2 q = p / max(halfSize, vec2(1.0));
                float d = length(q) - 1.0;
                alpha = 1.0 - smoothstep(-0.02, 0.02, d);
            } else if (uShape == 2) {
                float r = min(uCorner, min(halfSize.x, halfSize.y));
                vec2 q = abs(p) - (halfSize - vec2(r));
                float d = length(max(q, vec2(0.0))) + min(max(q.x, q.y), 0.0) - r;
                alpha = 1.0 - smoothstep(-1.0, 1.0, d);
            }
            float a = uColor.a * alpha;
            gl_FragColor = vec4(uColor.rgb * a, a);
        }
    """

    const val TILES_FRAG = """
        precision mediump float;
        uniform sampler2D uTex;
        uniform float uScale;
        uniform float uMirror;
        uniform vec2 uOffset;
        varying vec2 vUv;
        float mirrorCoord(float v) {
            float m = mod(v, 2.0);
            if (m < 0.0) m += 2.0;
            return m > 1.0 ? 2.0 - m : m;
        }
        void main() {
            vec2 uv = (vUv - 0.5) / max(uScale, 0.1) + 0.5 + uOffset;
            if (uMirror > 0.5) {
                uv = vec2(mirrorCoord(uv.x), mirrorCoord(uv.y));
            } else {
                uv = fract(uv);
            }
            gl_FragColor = texture2D(uTex, uv);
        }
    """

    const val WAVE_FRAG = """
        precision mediump float;
        uniform sampler2D uTex;
        uniform float uPhase;
        uniform float uSpacing;
        uniform float uMagnitude;
        uniform float uAngle;
        varying vec2 vUv;
        void main() {
            float c = cos(uAngle);
            float s = sin(uAngle);
            vec2 d = vUv - 0.5;
            vec2 r = vec2(d.x * c - d.y * s, d.x * s + d.y * c);
            float wave = sin((r.y * uSpacing + uPhase) * 6.2831853) * uMagnitude;
            r.x += wave;
            vec2 back = vec2(r.x * c + r.y * s, -r.x * s + r.y * c) + 0.5;
            gl_FragColor = texture2D(uTex, clamp(back, vec2(0.0), vec2(1.0)));
        }
    """

    const val RIPPLE_FRAG = """
        precision mediump float;
        uniform sampler2D uTex;
        uniform float uFreq;
        uniform float uStrength;
        uniform float uPhase;
        uniform float uRadius;
        varying vec2 vUv;
        void main() {
            vec2 delta = vUv - 0.5;
            float dist = max(length(delta), 0.0001);
            float ripple = sin((dist * uFreq - uPhase) * 6.2831853) * uStrength;
            float falloff = smoothstep(max(uRadius, 0.1), 0.02, dist);
            vec2 shifted = vUv + (delta / dist) * ripple * falloff;
            gl_FragColor = texture2D(uTex, clamp(shifted, vec2(0.0), vec2(1.0)));
        }
    """

    const val SWIRL_FRAG = """
        precision mediump float;
        uniform sampler2D uTex;
        uniform float uStrength;
        uniform float uRadius;
        varying vec2 vUv;
        void main() {
            vec2 d = vUv - 0.5;
            float dist = length(d);
            float r = max(uRadius, 0.05);
            if (dist < r) {
                float pct = (r - dist) / r;
                float theta = pct * pct * uStrength * 6.2831853;
                float s = sin(theta);
                float c = cos(theta);
                d = vec2(d.x * c - d.y * s, d.x * s + d.y * c);
            }
            gl_FragColor = texture2D(uTex, clamp(d + 0.5, vec2(0.0), vec2(1.0)));
        }
    """

    const val MIRROR_FRAG = """
        precision mediump float;
        uniform sampler2D uTex;
        varying vec2 vUv;
        void main() {
            float x = vUv.x > 0.5 ? 1.0 - vUv.x : vUv.x;
            gl_FragColor = texture2D(uTex, vec2(x, vUv.y));
        }
    """

    const val COLOR_GRADE_FRAG = """
        precision mediump float;
        uniform sampler2D uTex;
        uniform float uExposure;
        uniform float uGamma;
        uniform float uOffset;
        uniform float uBrightness;
        uniform float uContrast;
        uniform float uSaturation;
        uniform float uHueShift;
        uniform float uHot;
        varying vec2 vUv;
        void main() {
            vec4 c = texture2D(uTex, vUv);
            float a = c.a;
            vec3 rgb = a > 0.001 ? c.rgb / a : c.rgb;
            float gain = pow(2.0, uExposure);
            rgb = max(rgb * gain + vec3(uOffset), vec3(0.0));
            rgb = pow(rgb, vec3(1.0 / max(uGamma, 0.05)));
            rgb = (rgb - 0.5) * (1.0 + uContrast) + 0.5 + vec3(uBrightness);
            float luma = dot(rgb, vec3(0.2126, 0.7152, 0.0722));
            rgb = mix(vec3(luma), rgb, 1.0 + uSaturation);
            if (abs(uHueShift) > 0.001) {
                float angle = uHueShift * 6.2831853;
                float ca = cos(angle);
                float sa = sin(angle);
                vec3 k = vec3(0.57735);
                rgb = rgb * ca + cross(k, rgb) * sa + k * dot(k, rgb) * (1.0 - ca);
            }
            if (uHot > 0.001) {
                float hi = smoothstep(0.55, 1.0, luma);
                rgb = mix(rgb, rgb + vec3(0.32, 0.22, 0.14) * uHot, hi);
            }
            rgb = clamp(rgb, vec3(0.0), vec3(1.0));
            gl_FragColor = vec4(rgb * a, a);
        }
    """

    const val BLUR_FRAG = """
        precision mediump float;
        uniform sampler2D uTex;
        uniform vec2 uDir;
        uniform float uStrength;
        varying vec2 vUv;
        void main() {
            vec4 sum = texture2D(uTex, vUv) * 0.227027;
            vec2 step1 = uDir * uStrength * 1.384615;
            vec2 step2 = uDir * uStrength * 3.230769;
            sum += texture2D(uTex, clamp(vUv + step1, 0.0, 1.0)) * 0.316216;
            sum += texture2D(uTex, clamp(vUv - step1, 0.0, 1.0)) * 0.316216;
            sum += texture2D(uTex, clamp(vUv + step2, 0.0, 1.0)) * 0.070270;
            sum += texture2D(uTex, clamp(vUv - step2, 0.0, 1.0)) * 0.070270;
            gl_FragColor = sum;
        }
    """

    const val ZOOM_BLUR_FRAG = """
        precision mediump float;
        uniform sampler2D uTex;
        uniform float uStrength;
        varying vec2 vUv;
        void main() {
            vec2 d = vUv - 0.5;
            vec4 sum = vec4(0.0);
            for (int i = 0; i < 6; i++) {
                float scale = 1.0 - uStrength * (float(i) / 5.0);
                sum += texture2D(uTex, clamp(d * scale + 0.5, 0.0, 1.0));
            }
            gl_FragColor = sum / 6.0;
        }
    """

    const val SHARPEN_FRAG = """
        precision mediump float;
        uniform sampler2D uTex;
        uniform vec2 uTexel;
        uniform float uStrength;
        varying vec2 vUv;
        void main() {
            vec4 c = texture2D(uTex, vUv);
            vec4 n = texture2D(uTex, clamp(vUv + vec2(0.0, -uTexel.y), 0.0, 1.0));
            vec4 s = texture2D(uTex, clamp(vUv + vec2(0.0, uTexel.y), 0.0, 1.0));
            vec4 e = texture2D(uTex, clamp(vUv + vec2(uTexel.x, 0.0), 0.0, 1.0));
            vec4 w = texture2D(uTex, clamp(vUv + vec2(-uTexel.x, 0.0), 0.0, 1.0));
            vec4 edge = c * 5.0 - (n + s + e + w);
            gl_FragColor = clamp(mix(c, edge, clamp(uStrength, 0.0, 1.0)), 0.0, 1.0);
        }
    """

    const val VIGNETTE_FRAG = """
        precision mediump float;
        uniform sampler2D uTex;
        uniform float uSize;
        uniform float uFeather;
        uniform float uStrength;
        varying vec2 vUv;
        void main() {
            vec4 c = texture2D(uTex, vUv);
            float dist = length((vUv - 0.5) * 2.0);
            float mask = smoothstep(uSize, uSize + max(uFeather, 0.05), dist);
            float shade = 1.0 - mask * clamp(uStrength, 0.0, 1.0);
            gl_FragColor = vec4(c.rgb * shade, c.a);
        }
    """

    const val RGB_SEP_FRAG = """
        precision mediump float;
        uniform sampler2D uTex;
        uniform float uAmount;
        varying vec2 vUv;
        void main() {
            vec2 off = vec2(uAmount, 0.0);
            float r = texture2D(uTex, clamp(vUv + off, 0.0, 1.0)).r;
            vec4 g = texture2D(uTex, vUv);
            float b = texture2D(uTex, clamp(vUv - off, 0.0, 1.0)).b;
            gl_FragColor = vec4(r, g.g, b, g.a);
        }
    """

    const val LUMA_KEY_FRAG = """
        precision mediump float;
        uniform sampler2D uTex;
        uniform float uLow;
        uniform float uHigh;
        varying vec2 vUv;
        void main() {
            vec4 c = texture2D(uTex, vUv);
            float a = c.a;
            vec3 rgb = a > 0.001 ? c.rgb / a : c.rgb;
            float luma = dot(rgb, vec3(0.2126, 0.7152, 0.0722));
            float mask = smoothstep(uLow, max(uHigh, uLow + 0.01), luma);
            gl_FragColor = vec4(rgb * a * mask, a * mask);
        }
    """

    fun compileProgram(vertSrc: String, fragSrc: String): Int {
        val vert = compileShader(GLES20.GL_VERTEX_SHADER, vertSrc)
        val frag = compileShader(GLES20.GL_FRAGMENT_SHADER, fragSrc)
        if (vert == 0 || frag == 0) return 0
        val program = GLES20.glCreateProgram()
        GLES20.glAttachShader(program, vert)
        GLES20.glAttachShader(program, frag)
        GLES20.glLinkProgram(program)
        val status = IntArray(1)
        GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, status, 0)
        GLES20.glDeleteShader(vert)
        GLES20.glDeleteShader(frag)
        if (status[0] == 0) {
            GLES20.glDeleteProgram(program)
            return 0
        }
        return program
    }

    private fun compileShader(type: Int, src: String): Int {
        val shader = GLES20.glCreateShader(type)
        GLES20.glShaderSource(shader, src)
        GLES20.glCompileShader(shader)
        val status = IntArray(1)
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, status, 0)
        if (status[0] == 0) {
            GLES20.glDeleteShader(shader)
            return 0
        }
        return shader
    }
}
