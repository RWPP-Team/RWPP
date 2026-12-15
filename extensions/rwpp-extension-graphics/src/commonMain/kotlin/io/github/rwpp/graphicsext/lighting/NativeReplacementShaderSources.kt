/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.graphicsext.lighting

/**
 * Complete RWPP-authored GLSL #version 130 replacements for every native shader asset so neither
 * desktop OpenGL nor Android SkSL depends on reading vanilla `assets/shaders/` source files.
 */
object NativeReplacementShaderSources {
    val PLAIN_VERTEX_SHADER: String = """
        #version 130
        varying vec4 v_color;
        varying vec2 v_texCoords;
        void main() {
          gl_Position = gl_ProjectionMatrix * gl_ModelViewMatrix * gl_Vertex;
          v_color = gl_Color;
          v_texCoords = vec2(gl_MultiTexCoord0);
        }
    """.trimIndent()

    val PLAIN_GDX_VERTEX_SHADER: String = """
        attribute vec4 a_position;
        attribute vec4 a_color;
        attribute vec2 a_texCoord0;
        uniform mat4 u_projTrans;
        varying vec4 v_color;
        varying vec2 v_texCoords;
        void main() {
          v_color = a_color;
          v_texCoords = a_texCoord0;
          gl_Position = u_projTrans * a_position;
        }
    """.trimIndent()

    val PLAIN_FRAGMENT_SHADER: String = """
        #version 130
        precision mediump float;
        varying vec4 v_color;
        varying vec2 v_texCoords;
        uniform sampler2D u_texture;
        void main() {
          gl_FragColor = texture2D(u_texture, v_texCoords) * v_color;
        }
    """.trimIndent()

    val ERROR_FRAGMENT_SHADER: String = """
        #version 130
        precision mediump float;
        varying vec4 v_color;
        varying vec2 v_texCoords;
        uniform sampler2D u_texture;
        uniform vec4 teamColor;
        void main() {
          vec4 sampleColor = texture2D(u_texture, v_texCoords);
          gl_FragColor = vec4(1.0, 0.92, 0.15, sampleColor.a) * v_color;
        }
    """.trimIndent()

    val POST_BASE_FRAGMENT_SHADER: String = """
        #version 130
        precision mediump float;
        varying vec4 v_color;
        varying vec2 v_texCoords;
        uniform sampler2D u_texture;
        void main() {
          vec4 scene = texture2D(u_texture, v_texCoords);
          gl_FragColor = vec4(scene.rgb, 1.0) * v_color;
        }
    """.trimIndent()

    val POST_DISPLACEMENT_FRAGMENT_SHADER: String = """
        #version 130
        precision mediump float;
        varying vec4 v_color;
        varying vec2 v_texCoords;
        uniform sampler2D u_texture;
        uniform sampler2D screenBase;
        uniform vec2 screenBaseSize;
        uniform vec2 u_resolution;
        uniform float u_offsetBy;
        uniform float u_uiScaling;
        void main() {
          vec2 usedScreenSize = u_resolution / max(screenBaseSize, vec2(1.0));
          vec2 screenUV = gl_FragCoord.xy / max(u_resolution * u_uiScaling, vec2(1.0));
          screenUV.y = 1.0 - screenUV.y;
          screenUV *= usedScreenSize;
          vec4 disp = texture2D(u_texture, v_texCoords);
          vec2 offset = u_offsetBy * (disp.xy - vec2(128.0 / 255.0)) * disp.a * v_color.a;
          vec2 sampleUv = clamp(screenUV + offset, vec2(0.0), usedScreenSize);
          gl_FragColor = texture2D(screenBase, sampleUv);
        }
    """.trimIndent()

    /** Smooth, branchless replacement for pureGreenTeamColor.frag, safe under linear filtering. */
    val PURE_GREEN_TEAM_COLOR_FRAGMENT_SHADER: String = """
        #version 130
        precision mediump float;
        varying vec4 v_color;
        varying vec2 v_texCoords;
        uniform sampler2D u_texture;
        uniform vec4 teamColor;
        void main() {
          vec4 c = texture2D(u_texture, v_texCoords);
          float rbDiff = abs(c.r - c.b);
          float greenLead = max(c.g - max(c.r, c.b), 0.0);
          float mask = step(0.0001, c.g) * (1.0 - smoothstep(0.032, 0.048, rbDiff));
          float baseLuma = 0.5 * (c.r + c.b);
          vec3 recolored = clamp(vec3(baseLuma) + teamColor.rgb * greenLead, vec3(0.0), vec3(1.0));
          c.rgb = mix(c.rgb, recolored, mask);
          gl_FragColor = c * v_color;
        }
    """.trimIndent()

    /** Compatible #version 130 replacement for vanilla's #version 150 hueShiftTeamColor.frag. */
    val HUE_SHIFT_TEAM_COLOR_FRAGMENT_SHADER: String = """
        #version 130
        precision mediump float;
        varying vec4 v_color;
        varying vec2 v_texCoords;
        uniform sampler2D u_texture;
        uniform vec4 teamColor;
        void main() {
          vec4 c = texture2D(u_texture, v_texCoords);
          float maxCh = max(c.r, max(c.g, c.b));
          float minCh = min(c.r, min(c.g, c.b));
          float chroma = maxCh - minCh;
          float mask = smoothstep(12.0 / 256.0, 18.0 / 256.0, chroma);
          vec3 recolored = clamp(vec3(minCh) + teamColor.rgb * chroma, vec3(0.0), vec3(1.0));
          c.rgb = mix(c.rgb, recolored, mask);
          gl_FragColor = c * v_color;
        }
    """.trimIndent()

    val HUE_ADD_TEAM_COLOR_FRAGMENT_SHADER: String = """
        #version 130
        precision mediump float;
        varying vec4 v_color;
        varying vec2 v_texCoords;
        uniform sampler2D u_texture;
        uniform vec4 teamColor;
        uniform float teamColorAmount;
        void main() {
          vec4 c = texture2D(u_texture, v_texCoords);
          c.rgb = clamp(c.rgb + teamColor.rgb * teamColorAmount, vec3(0.0), vec3(1.0));
          gl_FragColor = c * v_color;
        }
    """.trimIndent()

    fun vertexForPath(path: String?): String? {
        val normalized = path?.replace('\\', '/')?.lowercase() ?: return null
        return when {
            normalized.endsWith("/plain.vert") || normalized == "plain.vert" -> PLAIN_VERTEX_SHADER
            normalized.endsWith("/plaingdx.vert") || normalized == "plaingdx.vert" -> PLAIN_GDX_VERTEX_SHADER
            else -> null
        }
    }

    fun fragmentForPath(path: String?): String? {
        val normalized = path?.replace('\\', '/')?.lowercase() ?: return null
        return when {
            normalized.endsWith("/plain.frag") || normalized == "plain.frag" -> PLAIN_FRAGMENT_SHADER
            normalized.endsWith("/error.frag") || normalized == "error.frag" -> ERROR_FRAGMENT_SHADER
            normalized.endsWith("/post_base.frag") || normalized == "post_base.frag" -> POST_BASE_FRAGMENT_SHADER
            normalized.endsWith("/post_displacement.frag") || normalized == "post_displacement.frag" ->
                POST_DISPLACEMENT_FRAGMENT_SHADER
            normalized.endsWith("/puregreenteamcolor.frag") || normalized == "puregreenteamcolor.frag" ->
                PURE_GREEN_TEAM_COLOR_FRAGMENT_SHADER
            normalized.endsWith("/hueshiftteamcolor.frag") || normalized == "hueshiftteamcolor.frag" ->
                HUE_SHIFT_TEAM_COLOR_FRAGMENT_SHADER
            normalized.endsWith("/hueaddteamcolor.frag") || normalized == "hueaddteamcolor.frag" ->
                HUE_ADD_TEAM_COLOR_FRAGMENT_SHADER
            else -> null
        }
    }
}
