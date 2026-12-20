package com.aerospeed.flight.ui.globe

import android.opengl.GLES30
import com.aerospeed.flight.service.DiagnosticsLogger

/**
 * OpenGL ES 3.0 GLSL shaders and safe compilation/linking helpers for the 3D Globe renderer.
 */
object GlobeShaders {

    const val GLOBE_VERTEX_SHADER = """#version 300 es
layout(location = 0) in vec3 aPos;
layout(location = 1) in vec2 aUv;

uniform mat4 uMvp;
uniform int uHasPack;
uniform sampler2D uElevTex;
uniform float uElevScale;

out vec3 vNormal;
out vec2 vUv;
out vec3 vWorldPos;
out float vElev;

void main() {
    float elev = (uHasPack == 1) ? texture(uElevTex, aUv).r : 0.0;
    vec3 displaced = aPos * (1.0 + elev * uElevScale);
    vNormal = aPos;
    vUv = aUv;
    vWorldPos = displaced;
    vElev = elev;
    gl_Position = uMvp * vec4(displaced, 1.0);
}
"""

    const val GLOBE_FRAGMENT_SHADER = """#version 300 es
precision highp float;

in vec3 vNormal;
in vec2 vUv;
in vec3 vWorldPos;
in float vElev;

uniform sampler2D uDayTex;
uniform sampler2D uElevTex;
uniform sampler2D uNightTex;
uniform int uHasPack;
uniform int uShowTerminator;
uniform vec3 uSunDir;
uniform vec3 uCamPos;

out vec4 fragColor;

void main() {
    vec3 N = normalize(vNormal);
    vec3 V = normalize(uCamPos - vWorldPos);
    float fresnel = pow(1.0 - max(dot(N, V), 0.0), 3.0);
    vec3 atmoColor = vec3(0.20, 0.56, 0.96) * fresnel * 0.55;

    if (uHasPack == 1) {
        vec3 upRef = (abs(N.y) < 0.999) ? vec3(0.0, 1.0, 0.0) : vec3(1.0, 0.0, 0.0);
        vec3 T = normalize(cross(upRef, N));
        vec3 B = normalize(cross(N, T));

        vec2 stepUv = vec2(1.0 / 2048.0, 1.0 / 1024.0);
        float eL = texture(uElevTex, vec2(fract(vUv.x - stepUv.x), vUv.y)).r;
        float eR = texture(uElevTex, vec2(fract(vUv.x + stepUv.x), vUv.y)).r;
        float eU = texture(uElevTex, vec2(vUv.x, clamp(vUv.y - stepUv.y, 0.001, 0.999))).r;
        float eD = texture(uElevTex, vec2(vUv.x, clamp(vUv.y + stepUv.y, 0.001, 0.999))).r;

        float bumpStrength = 3.2;
        vec3 perturbedN = normalize(N + T * ((eL - eR) * bumpStrength) + B * ((eU - eD) * bumpStrength));

        vec3 dayColor = texture(uDayTex, vUv).rgb;
        vec3 nightColor = texture(uNightTex, vUv).rgb;

        if (uShowTerminator == 1) {
            float ndotl = dot(perturbedN, normalize(uSunDir));
            float dayFactor = smoothstep(-0.18, 0.22, ndotl);
            float diffuse = max(ndotl, 0.0) * 0.88 + 0.16;
            vec3 litDay = dayColor * diffuse;

            vec3 nightBase = dayColor * 0.045 + vec3(0.008, 0.016, 0.036);
            vec3 cityLights = pow(nightColor, vec3(0.85)) * vec3(1.35, 1.15, 0.82) * 1.45;
            vec3 darkSide = nightBase + cityLights;

            float twilight = exp(-pow(ndotl * 7.0, 2.0)) * 0.15;
            vec3 twilightBand = vec3(0.95, 0.42, 0.16) * twilight;

            vec3 finalColor = mix(darkSide, litDay, dayFactor) + twilightBand + atmoColor * (0.35 + 0.65 * dayFactor);
            fragColor = vec4(finalColor, 1.0);
        } else {
            vec3 camLight = normalize(uCamPos);
            float ndotl = dot(perturbedN, camLight);
            float diffuse = max(ndotl, 0.0) * 0.72 + 0.34;
            vec3 finalColor = dayColor * diffuse + atmoColor * 0.70;
            fragColor = vec4(finalColor, 1.0);
        }
    } else {
        // Offline procedural deep-navy ocean sphere with crisp 15-deg lat/lon graticule
        vec3 baseOcean = vec3(0.032, 0.072, 0.140);

        float lonDeg = vUv.x * 360.0 - 180.0;
        float latDeg = 90.0 - vUv.y * 180.0;

        float lonCell = abs(fract((lonDeg + 180.0) / 15.0 + 0.5) - 0.5) * 15.0;
        float latCell = abs(fract((latDeg + 90.0) / 15.0 + 0.5) - 0.5) * 15.0;
        float lonW = max(fwidth(lonDeg) * 1.1, 0.12);
        float latW = max(fwidth(latDeg) * 1.1, 0.12);

        float lonLine = 1.0 - smoothstep(0.0, lonW, lonCell);
        float latLine = 1.0 - smoothstep(0.0, latW, latCell);
        float eqLine = 1.0 - smoothstep(0.0, latW * 1.4, abs(latDeg));
        float grid = max(lonLine, latLine);

        vec3 oceanColor = mix(baseOcean, vec3(0.10, 0.22, 0.36), grid * 0.38);
        oceanColor = mix(oceanColor, vec3(0.16, 0.46, 0.66), eqLine * 0.42);

        if (uShowTerminator == 1) {
            float ndotl = dot(N, normalize(uSunDir));
            float dayFactor = smoothstep(-0.18, 0.22, ndotl);
            float twilight = exp(-pow(ndotl * 7.0, 2.0)) * 0.12;
            vec3 twilightBand = vec3(0.85, 0.40, 0.18) * twilight;
            vec3 shaded = oceanColor * mix(0.45, 1.15, dayFactor) + twilightBand;
            fragColor = vec4(shaded + atmoColor * (0.45 + 0.55 * dayFactor), 1.0);
        } else {
            float ndotl = max(dot(N, normalize(uCamPos)), 0.0);
            vec3 shaded = oceanColor * (0.68 + 0.36 * ndotl);
            fragColor = vec4(shaded + atmoColor * 0.85, 1.0);
        }
    }
}
"""

    const val LINE_VERTEX_SHADER = """#version 300 es
layout(location = 0) in vec3 aPos;

uniform mat4 uMvp;
uniform float uPointSize;

void main() {
    gl_Position = uMvp * vec4(aPos, 1.0);
    gl_PointSize = uPointSize;
}
"""

    const val LINE_FRAGMENT_SHADER = """#version 300 es
precision mediump float;

uniform vec4 uColor;
uniform int uIsPoint;

out vec4 fragColor;

void main() {
    if (uIsPoint == 1) {
        vec2 c = gl_PointCoord - vec2(0.5);
        float dist = length(c);
        if (dist > 0.5) discard;
        float alpha = smoothstep(0.5, 0.34, dist) * uColor.a;
        fragColor = vec4(uColor.rgb, alpha);
    } else {
        fragColor = uColor;
    }
}
"""

    fun compileShader(type: Int, source: String, label: String): Int {
        val shader = GLES30.glCreateShader(type)
        if (shader == 0) {
            DiagnosticsLogger.log("GLOBE", "glCreateShader failed for $label")
            return 0
        }
        GLES30.glShaderSource(shader, source)
        GLES30.glCompileShader(shader)
        val status = IntArray(1)
        GLES30.glGetShaderiv(shader, GLES30.GL_COMPILE_STATUS, status, 0)
        if (status[0] == 0) {
            val info = GLES30.glGetShaderInfoLog(shader)
            DiagnosticsLogger.log("GLOBE", "Shader compile error ($label): $info")
            GLES30.glDeleteShader(shader)
            return 0
        }
        return shader
    }

    fun linkProgram(vertexSource: String, fragmentSource: String, label: String): Int {
        val vs = compileShader(GLES30.GL_VERTEX_SHADER, vertexSource, "${label}_vs")
        if (vs == 0) return 0
        val fs = compileShader(GLES30.GL_FRAGMENT_SHADER, fragmentSource, "${label}_fs")
        if (fs == 0) {
            GLES30.glDeleteShader(vs)
            return 0
        }
        val program = GLES30.glCreateProgram()
        if (program == 0) {
            GLES30.glDeleteShader(vs)
            GLES30.glDeleteShader(fs)
            DiagnosticsLogger.log("GLOBE", "glCreateProgram failed for $label")
            return 0
        }
        GLES30.glAttachShader(program, vs)
        GLES30.glAttachShader(program, fs)
        GLES30.glLinkProgram(program)
        val linkStatus = IntArray(1)
        GLES30.glGetProgramiv(program, GLES30.GL_LINK_STATUS, linkStatus, 0)
        GLES30.glDeleteShader(vs)
        GLES30.glDeleteShader(fs)
        if (linkStatus[0] == 0) {
            val info = GLES30.glGetProgramInfoLog(program)
            DiagnosticsLogger.log("GLOBE", "Program link error ($label): $info")
            GLES30.glDeleteProgram(program)
            return 0
        }
        return program
    }
}
