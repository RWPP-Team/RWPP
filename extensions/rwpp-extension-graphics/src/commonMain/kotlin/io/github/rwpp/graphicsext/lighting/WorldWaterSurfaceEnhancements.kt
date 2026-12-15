/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

@file:Suppress("UNUSED_PARAMETER", "unused")

package io.github.rwpp.graphicsext.lighting

/** Native semantic terrain tags are cached once and used as the water/lava material mask. */
internal data class WorldSurfaceTileTraits(
    val water: Boolean,
    val waterBridge: Boolean,
    val lava: Boolean,
    val cliff: Boolean
)

internal fun worldSurfaceMaterial(traits: WorldSurfaceTileTraits): WorldSurfaceMaterial? = when {
    traits.water && !traits.waterBridge -> WorldSurfaceMaterial.WATER
    traits.lava && !traits.cliff -> WorldSurfaceMaterial.LAVA
    else -> null
}

internal enum class WorldSurfaceMaterial(val shaderValue: Float) {
    WATER(0f), LAVA(1f)
}

internal data class WorldSurfaceTileRect(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float
)

internal fun worldSurfaceScreenRect(
    tileX: Int,
    tileY: Int,
    tileWidth: Int,
    tileHeight: Int,
    cameraX: Float,
    cameraY: Float,
    zoom: Float
): WorldSurfaceTileRect = WorldSurfaceTileRect(
    left = (tileX * tileWidth - cameraX) * zoom,
    top = (tileY * tileHeight - cameraY) * zoom,
    right = ((tileX + 1) * tileWidth - cameraX) * zoom,
    bottom = ((tileY + 1) * tileHeight - cameraY) * zoom
)

/**
 * Shared world-space wave functions. Runtime terrain processing happens on the final composed
 * map cache in DesktopWorldTerrainMaterials, including banks and detail layers.
 */
internal object DesktopWorldWaterSurfaceEnhancements {
    /** Directional normal waves and restrained sky/specular response, evaluated in world space. */
    internal val FRAGMENT_SHADER = """
        #version 130
        precision mediump float;
        varying vec4 v_color;
        varying vec2 v_texCoords;
        varying vec2 v_worldPosition;
        uniform sampler2D u_texture;
        uniform vec2 u_cameraRender;
        uniform float u_zoom;
        uniform float u_time;
        uniform float u_material;

        float hashWater(vec2 p) {
          vec3 q = fract(vec3(p.xyx) * 0.1031);
          q += dot(q, q.yzx + 33.33);
          return fract((q.x + q.y) * q.z);
        }
        // Smooth noise plus analytic derivatives; no texture fetch, random-per-frame or UV warp.
        vec3 waterNoise(vec2 p) {
          vec2 i = floor(p), f = fract(p);
          vec2 u = f * f * (3.0 - 2.0 * f);
          vec2 du = 6.0 * f * (1.0 - f);
          float a = hashWater(i), b = hashWater(i + vec2(1.0, 0.0));
          float c = hashWater(i + vec2(0.0, 1.0)), d = hashWater(i + vec2(1.0));
          return vec3(mix(mix(a,b,u.x), mix(c,d,u.x), u.y),
            mix(b-a,d-c,u.y) * du.x, mix(c-a,d-b,u.x) * du.y);
        }

        // Multi-scale directional wavelets + domain-warped capillary chop, strictly band-limited
        // by world footprint so water stays crisp up close and never shimmers when zoomed out.
        vec2 waterSlope(vec2 p, float t, vec2 footprint) {
          vec2 k1 = vec2(0.082,0.044);
          vec2 k2 = vec2(-0.052,0.076);
          vec2 k3 = vec2(0.145,-0.098);
          vec2 k4 = vec2(-0.118,-0.155);
          float f1 = 1.0-smoothstep(0.75,2.1,dot(abs(k1),footprint));
          float f2 = 1.0-smoothstep(0.75,2.1,dot(abs(k2),footprint));
          float f3 = 1.0-smoothstep(0.65,1.9,dot(abs(k3),footprint));
          float f4 = 1.0-smoothstep(0.55,1.65,dot(abs(k4),footprint));
          float fc = 1.0-smoothstep(0.9,2.8,max(footprint.x,footprint.y));
          vec3 bend = waterNoise(p*0.013+vec2(-t*0.018,t*0.011));
          float warp = (bend.x-0.5)*3.4;
          // Precomputed unit wave vectors eliminate 4 per-pixel sqrt/inversesqrt calls.
          vec2 s = vec2(0.8811,0.4728)*0.125*cos(dot(p,k1)+warp-t*0.72)*f1
                 + vec2(-0.5647,0.8253)*0.095*cos(dot(p,k2)-warp*0.6-t*0.58+1.7)*f2;
          if (fc > 0.001 || f3 > 0.001 || f4 > 0.001) {
            vec3 chop = waterNoise(p*0.048+vec2(t*0.055,-t*0.036)+bend.yz*0.45);
            s += vec2(0.8286,-0.5599)*0.068*cos(dot(p,k3)+chop.x*1.6-t*1.05+0.9)*f3
               + vec2(-0.6058,-0.7956)*0.044*cos(dot(p,k4)-chop.x*1.2-t*1.22+2.4)*f4
               + chop.yz*0.075*fc;
          }
          return s;
        }

        // Animated underwater caustic web for shallow coastal shelves.
        float waterCaustics(vec2 p, float t, vec2 footprint) {
          float fade = 1.0-smoothstep(0.8,2.6,max(footprint.x,footprint.y));
          if (fade <= 0.001) return 0.0;
          float n1 = waterNoise(p*0.058+vec2(t*0.048,-t*0.031)).x;
          float n2 = waterNoise(p*0.072+vec2(-t*0.037,t*0.052)+vec2(4.2,9.1)).x;
          float web = clamp(1.0-abs(n1-n2)*3.1,0.0,1.0);
          return web*web*web*fade;
        }

        vec2 waterSlope(vec2 p, float t) { return waterSlope(p,t,fwidth(p)); }

        void main() {
          vec4 original = texture2D(u_texture, v_texCoords);
          vec3 color = original.rgb;
          // The draw position is already camera-relative and zoomed by the native Map path.
          // Recover world coordinates from it so every tile uses one shared phase without
          // per-tile uniforms (which would force the JavaCanvas GL batch to flush each cell).
          vec2 world = v_worldPosition;

          if (u_material < 0.5) {
            vec2 slope = waterSlope(world, u_time);
            vec3 normal = normalize(vec3(-slope, 1.0));
            // Same sun as terrain relief and the down-right unit/building shadows.
            vec3 lightDir = normalize(vec3(-0.55, -0.55, 0.82));
            vec3 halfDir = normalize(lightDir + vec3(0.0, 0.0, 1.0));
            float diffuse = dot(normal, lightDir);
            float wavelets = smoothstep(0.26, 0.80,
              waterNoise(world * 0.046 + vec2(-u_time * 0.042, u_time * 0.022)).x);
            float glint = pow(max(dot(normal, halfDir), 0.0), 88.0) * (0.15 + 0.85 * wavelets);
            float sheen = pow(max(dot(normal, halfDir), 0.0), 22.0) * 0.14;
            float fresnel = 0.03 + 0.42 * pow(1.0 - normal.z, 3.2);
            float luma = dot(original.rgb, vec3(0.2126, 0.7152, 0.0722));
            vec3 marine = mix(vec3(luma), original.rgb, 0.30) * vec3(0.84, 0.90, 0.94);
            vec3 body = marine * (0.86 + 0.28 * diffuse);
            vec3 sky = vec3(0.56, 0.66, 0.73);
            vec3 reflection = mix(body, sky, fresnel);
            color = reflection + vec3(0.98, 0.95, 0.86) * (glint * 0.34 + sheen * 0.10);
          } else {
            float heatA = sin(dot(world, vec2(0.041, 0.027)) + u_time * 0.74);
            float heatB = sin(dot(world, vec2(-0.018, 0.052)) - u_time * 0.53);
            float heat = clamp(0.5 + 0.28 * heatA + 0.22 * heatB, 0.0, 1.0);
            float glow = smoothstep(0.48, 0.94, heat);
            vec3 molten = mix(vec3(0.22, 0.035, 0.008), vec3(1.0, 0.30, 0.035), heat);
            color = mix(original.rgb, molten + vec3(0.45, 0.12, 0.01) * glow, original.a * 0.82);
          }

          gl_FragColor = vec4(color, original.a) * v_color;
        }
    """.trimIndent()

    /** Native plain.vert contract with world-coordinate interpolation for continuous lighting. */
    internal val VERTEX_SHADER = """
        #version 130
        varying vec4 v_color;
        varying vec2 v_texCoords;
        varying vec2 v_worldPosition;
        uniform vec2 u_cameraRender;
        uniform float u_zoom;
        void main() {
          gl_Position = gl_ProjectionMatrix * gl_ModelViewMatrix * gl_Vertex;
          v_color = gl_Color;
          v_texCoords = vec2(gl_MultiTexCoord0);
          v_worldPosition = gl_Vertex.xy / max(u_zoom, 0.0001) + u_cameraRender;
        }
    """.trimIndent()

}

