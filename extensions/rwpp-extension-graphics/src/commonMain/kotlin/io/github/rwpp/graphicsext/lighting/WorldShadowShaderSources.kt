/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.graphicsext.lighting

object WorldShadowShaderSources {
    val FRAGMENT_SHADER = """
        #version 130
        precision mediump float;
        varying vec4 v_color;
        varying vec2 v_texCoords;
        uniform sampler2D u_texture;
        uniform vec4 u_shadowUv;
        uniform vec2 u_shadowTexel;
        uniform float u_shadowSoft;
        float silhouette(vec2 p, vec2 lo, vec2 hi) {
          if (p.x < lo.x || p.y < lo.y || p.x > hi.x || p.y > hi.y) return 0.0;
          return texture2D(u_texture, p).a;
        }
        void main() {
          vec2 lo = u_shadowUv.xy + u_shadowTexel * 0.5;
          vec2 hi = max(lo, u_shadowUv.zw - u_shadowTexel * 0.5);
          // Smooth 5-tap rotated disk kernel leveraging hardware bilinear filtering (61% fewer texture
          // fetches per shadow pixel than the prior 13-tap 2-ring filter, with crisp contact core).
          vec2 d = u_shadowTexel * 1.48 * (1.0 + u_shadowSoft * 0.92);
          vec2 tA = vec2(d.x, d.y * 0.42);
          vec2 tB = vec2(-d.x * 0.42, d.y);
          float center = silhouette(v_texCoords, lo, hi);
          float ring = silhouette(v_texCoords + tA, lo, hi)
            + silhouette(v_texCoords - tA, lo, hi)
            + silhouette(v_texCoords + tB, lo, hi)
            + silhouette(v_texCoords - tB, lo, hi);
          float penumbra = center * 0.28 + ring * 0.18;
          float contact = center * 0.68 + ring * 0.08;
          // Grounded objects get a tighter contact core inside the soft cool-sky penumbra;
          // airborne units diffuse smoothly into pure penumbra as altitude rises.
          float a = mix(contact * 0.52 + penumbra * 0.48, penumbra, u_shadowSoft * 0.78);
          gl_FragColor = vec4(0.03, 0.05, 0.095, a * mix(0.92, 0.58, u_shadowSoft) * v_color.a);
        }
    """.trimIndent()
}