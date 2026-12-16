/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.graphicsext.lighting

/**
 * SkSL programs for Android RuntimeShader / Skia RuntimeEffect.
 *
 * - Canonical parity programs (`TERRAIN`, `POST`, `POST_DISPLACEMENT`, `SHADOW`, `UNIT_MASK`,
 *   `BACKGROUND`, `NATIVE_*`) adapt the exact desktop GLSL sources for GL/SkSL parity verification.
 * - Mobile-optimized programs (`TERRAIN_MOBILE`, `POST_MOBILE`, `POST_DISPLACEMENT_MOBILE`) run on
 *   Android GPUs (Immortalis/Mali/Adreno) using FP16 (`half`) color math, direct hardware-bilinear
 *   terrain/lava masks (eliminating nested `BACKGROUND` child shaders and bit-unpacking), zero
 *   redundant unpremultiply divisions on opaque inputs, and reduced full-screen texture bandwidth.
 */
internal object WorldCanvasShaderSources {
    val TERRAIN by lazy { WorldShaderDialect.sksl(WorldTerrainShaderSources.FRAGMENT_SHADER, terrainMask = true) }
    val POST by lazy { WorldShaderDialect.sksl(WorldPostShaderSources.FRAGMENT_SHADER) }
    val POST_DISPLACEMENT by lazy { WorldShaderDialect.sksl(WorldPostShaderSources.DISPLACEMENT_FRAGMENT_SHADER) }
    val SHADOW by lazy { WorldShaderDialect.sksl(WorldShadowShaderSources.FRAGMENT_SHADER) }
    val UNIT_MASK by lazy { WorldShaderDialect.sksl(WorldUnitShaderSources.FRAGMENT_SHADER) }
    val BACKGROUND by lazy {
        WorldShaderDialect.sksl(
            WorldUnitShaderSources.BACKGROUND_FRAGMENT_SHADER,
            backgroundMask = true
        )
    }

    // Complete SkSL adaptations of all RWPP native-shader replacements.
    val NATIVE_PLAIN by lazy { WorldShaderDialect.sksl(NativeReplacementShaderSources.PLAIN_FRAGMENT_SHADER) }
    val NATIVE_ERROR by lazy { WorldShaderDialect.sksl(NativeReplacementShaderSources.ERROR_FRAGMENT_SHADER) }
    val NATIVE_POST_BASE by lazy { WorldShaderDialect.sksl(NativeReplacementShaderSources.POST_BASE_FRAGMENT_SHADER) }
    val NATIVE_POST_DISPLACEMENT by lazy {
        WorldShaderDialect.sksl(NativeReplacementShaderSources.POST_DISPLACEMENT_FRAGMENT_SHADER)
    }
    val NATIVE_PURE_GREEN_TEAM_COLOR by lazy {
        WorldShaderDialect.sksl(NativeReplacementShaderSources.PURE_GREEN_TEAM_COLOR_FRAGMENT_SHADER)
    }
    val NATIVE_HUE_SHIFT_TEAM_COLOR by lazy {
        WorldShaderDialect.sksl(NativeReplacementShaderSources.HUE_SHIFT_TEAM_COLOR_FRAGMENT_SHADER)
    }
    val NATIVE_HUE_ADD_TEAM_COLOR by lazy {
        WorldShaderDialect.sksl(NativeReplacementShaderSources.HUE_ADD_TEAM_COLOR_FRAGMENT_SHADER)
    }

    /**
     * Mobile-optimized FP16 terrain & water material shader for Android API 33+ RuntimeShader.
     *
     * Key wins over desktop-ported `TERRAIN`:
     * - Transparent pixel early-out skips empty water/off-map pixels in 1 instruction.
     * - Conditional unpremultiply only runs on semi-transparent shoreline pixels (`a < 0.996`).
     * - Hardware `FILTER_MODE_LINEAR` on opaque `u_terrainMask` (`R=water, G=coast, B=cliff`)
     *   plus optional `ALPHA_8` `u_lavaMask` removes all bit-unpacking ALU and nearest-neighbor
     *   coastline shimmer.
     * - FP16 (`half3`) lighting/grading + streamlined noise/wave octaves for 2x mobile ALU throughput.
     */
    val TERRAIN_MOBILE: String = """
        uniform shader u_texture;
        uniform shader u_terrainMask;
        uniform shader u_lavaMask;
        uniform float2 rwppSize_u_texture;
        uniform float2 rwppWorldOrigin;
        uniform float2 rwppWorldPerPixel;
        uniform float2 u_maskWorldOrigin;
        uniform float2 u_maskPixelScale;
        uniform float2 u_mapWorldSize;
        uniform float u_cacheScale;
        uniform float u_time;
        uniform float u_lightStrength;
        uniform float u_waveStrength;
        uniform float u_wetStrength;
        uniform float u_terrainHighlights;
        uniform float u_skipLavaSpill;

        half lumaH(half3 c) { return dot(c, half3(0.2126, 0.7152, 0.0722)); }

        half tPow24(half x) { half x2 = x * x; half x4 = x2 * x2; half x8 = x4 * x4; return x8 * x8 * x8; }
        half tPow26(half x) { half x2 = x * x; half x4 = x2 * x2; half x8 = x4 * x4; return x8 * x8 * x8 * x2; }
        half tPow36(half x) { half x2 = x * x; half x4 = x2 * x2; half x8 = x4 * x4; half x16 = x8 * x8; return x16 * x16 * x4; }

        float hashWaterM(float2 p) {
          float3 q = fract(float3(p.xyx) * 0.1031);
          q += dot(q, q.yzx + 33.33);
          return fract((q.x + q.y) * q.z);
        }

        half3 waterNoiseM(float2 p) {
          float2 i = floor(p);
          float2 f = fract(p);
          float2 u = f * f * (3.0 - 2.0 * f);
          float2 du = 6.0 * f * (1.0 - f);
          float a = hashWaterM(i);
          float b = hashWaterM(i + float2(1.0, 0.0));
          float c = hashWaterM(i + float2(0.0, 1.0));
          float d = hashWaterM(i + float2(1.0, 1.0));
          return half3(
            half(mix(mix(a, b, u.x), mix(c, d, u.x), u.y)),
            half(mix(b - a, d - c, u.y) * du.x),
            half(mix(c - a, d - b, u.x) * du.y)
          );
        }

        half2 waterSlopeM(float2 p, float t, float2 footprint) {
          float2 k1 = float2(0.082, 0.044);
          float2 k2 = float2(-0.052, 0.076);
          half f1 = half(1.0 - smoothstep(0.75, 2.1, dot(abs(k1), footprint)));
          half f2 = half(1.0 - smoothstep(0.75, 2.1, dot(abs(k2), footprint)));
          half fc = half(1.0 - smoothstep(0.9, 2.6, max(footprint.x, footprint.y)));
          half3 bend = waterNoiseM(p * 0.013 + float2(-t * 0.018, t * 0.011));
          float warp = (float(bend.x) - 0.5) * 3.4;
          half2 s = half2(0.8811, 0.4728) * half(0.128 * cos(dot(p, k1) + warp - t * 0.72)) * f1
                  + half2(-0.5647, 0.8253) * half(0.098 * cos(dot(p, k2) - warp * 0.6 - t * 0.58 + 1.7)) * f2;
          if (fc > half(0.01)) {
            float2 k3 = float2(0.145, -0.098);
            half3 chop = waterNoiseM(p * 0.048 + float2(t * 0.055, -t * 0.036) + float2(bend.yz) * 0.45);
            s += half2(0.8286, -0.5599) * half(0.072 * cos(dot(p, k3) + float(chop.x) * 1.6 - t * 1.05 + 0.9)) * fc
               + chop.yz * half(0.082) * fc;
          }
          return s;
        }

        half waterCausticsM(float2 p, float t, float worldPixel) {
          half fade = half(1.0 - smoothstep(0.8, 2.4, worldPixel));
          if (fade <= half(0.01)) return half(0.0);
          half n1 = waterNoiseM(p * 0.058 + float2(t * 0.048, -t * 0.031)).x;
          half n2 = waterNoiseM(p * 0.072 + float2(-t * 0.037, t * 0.052) + float2(4.2, 9.1)).x;
          half web = clamp(half(1.0) - abs(n1 - n2) * half(3.1), half(0.0), half(1.0));
          return web * web * web * fade;
        }

        half4 terrainMaskM(float2 worldPos) {
          return u_terrainMask.eval((worldPos - u_maskWorldOrigin) * u_maskPixelScale);
        }

        half lavaAtM(float2 worldPos) {
          return u_lavaMask.eval((worldPos - u_maskWorldOrigin) * u_maskPixelScale).a;
        }

        half3 sampleTerrainRgb(float2 px, float2 maxPx) {
          half4 s = u_texture.eval(clamp(px, float2(0.5), maxPx));
          return s.a < half(0.996) ? s.rgb / max(s.a, half(0.001)) : s.rgb;
        }

        half4 main(float2 rwppPixel) {
          half4 raw = u_texture.eval(rwppPixel);
          if (raw.a <= half(0.002)) return half4(0.0);
          half3 origRgb = raw.a < half(0.996) ? raw.rgb / max(raw.a, half(0.001)) : raw.rgb;

          float2 world = rwppWorldOrigin + rwppPixel * rwppWorldPerPixel;
          if (world.x < 0.0 || world.y < 0.0 || world.x > u_mapWorldSize.x || world.y > u_mapWorldSize.y) {
            return half4(0.0);
          }
          half4 tags = terrainMaskM(world);
          half water = clamp(tags.r, half(0.0), half(1.0));
          half coastDistance = (tags.g - half(0.5)) * half(12.0);
          half cliff = half(1.0) - smoothstep(half(0.15), half(0.92), tags.b);
          half lavaHere = u_skipLavaSpill < 0.5 ? lavaAtM(world) : half(0.0);

          half3 sun = half3(-0.4898, -0.4898, 0.7303);
          half3 halfSun = half3(-0.2738, -0.2738, 0.9220);
          half lightStr = half(u_lightStrength);
          half lightClamped = min(lightStr, half(1.4));
          float worldPixel = max(rwppWorldPerPixel.x, rwppWorldPerPixel.y);

          half3 land = origRgb;
          if (water < half(0.998)) {
            half detailFade = half(1.0 - smoothstep(3.0, 9.5, worldPixel));
            half center = lumaH(origRgb);
            half gradX = half(0.0), gradY = half(0.0);
            half3 neighborhood = origRgb;
            if (detailFade > half(0.01)) {
              float stepPx = max(u_cacheScale, 1.0);
              float2 maxPx = rwppSize_u_texture - float2(0.5);
              half3 rightC = sampleTerrainRgb(rwppPixel + float2(stepPx, 0.0), maxPx);
              half3 bottomC = sampleTerrainRgb(rwppPixel + float2(0.0, stepPx), maxPx);
              gradX = (lumaH(rightC) - center) * half(2.0);
              gradY = (lumaH(bottomC) - center) * half(2.0);
              neighborhood = (origRgb + rightC + bottomC) * half(0.333333);
            }
            half interior = smoothstep(half(0.15), half(1.15), abs(coastDistance));
            half nLuma = lumaH(neighborhood);
            half chroma = max(neighborhood.r, max(neighborhood.g, neighborhood.b))
                        - min(neighborhood.r, min(neighborhood.g, neighborhood.b));
            half paleMatte = smoothstep(half(0.48), half(0.78), nLuma)
                           * (half(1.0) - smoothstep(half(0.08), half(0.22), chroma));
            half grass = smoothstep(half(0.025), half(0.12), neighborhood.g - max(neighborhood.r, neighborhood.b));
            half3 broad = waterNoiseM(world * 0.006 + float2(19.3, 7.6));
            half3 detail = detailFade > half(0.04)
              ? waterNoiseM(world * 0.021 + float2(7.1, 13.8))
              : half3(0.5, 0.0, 0.0);
            half roughness = mix(half(1.0), half(0.20), paleMatte);
            half2 slope = ((broad.yz * half(0.30) + detail.yz * half(0.105) * detailFade) * roughness
                + half2(gradX, gradY) * half(clamp(u_cacheScale, 0.1, 1.0))
                  * mix(half(3.9), half(1.85), grass) * mix(half(1.0), half(0.34), paleMatte) * detailFade) * interior;
            slope *= mix(half(1.0), half(1.38), cliff);
            half bank = half(1.0) - smoothstep(half(0.0), half(1.7), abs(coastDistance));
            if (bank > half(0.01)) {
              half2 coastSlope = half2(
                terrainMaskM(world + float2(4.0, 0.0)).g - tags.g,
                terrainMaskM(world + float2(0.0, 4.0)).g - tags.g
              ) * half(2.0);
              slope -= coastSlope * half(1.85) * bank;
            }
            half3 normal = normalize(half3(-slope, half(1.0)));
            half reliefLight = clamp(dot(normal, sun) - sun.z, half(-0.40), half(0.28));
            half variation = ((broad.x - half(0.5)) * half(0.24) + (detail.x - half(0.5)) * half(0.055) * detailFade)
                           * roughness * interior;
            half cavity = clamp(nLuma - center - half(0.010), half(0.0), half(0.14))
                        * mix(half(1.45), half(0.62), grass) * (half(1.0) - paleMatte * half(0.82))
                        * mix(half(1.0), half(1.35), cliff) * detailFade * interior;
            half microEdge = clamp(center - nLuma, half(-0.08), half(0.08)) * half(0.18)
                           * detailFade * interior * (half(1.0) - paleMatte * half(0.85)) * lightClamped;
            half3 albedo = mix(origRgb, neighborhood, mix(half(0.04), half(0.26), paleMatte) * interior * (half(1.0) - cliff * half(0.55)));
            albedo = clamp(albedo + half3(microEdge), half3(0.0), half3(1.0));

            half sunDelta = (variation + reliefLight * half(0.96) - cavity * half(0.88) - bank * half(0.065)) * lightStr;
            half illumination = clamp(mix(half(1.045), half(1.0), paleMatte) + sunDelta, half(0.52), half(1.48));
            half sunSide = clamp(reliefLight * half(2.8), half(0.0), half(1.0)) * lightClamped * mix(half(1.0), half(0.35), paleMatte);
            half shadeSide = clamp(-reliefLight * half(2.6) + cavity * half(3.2), half(0.0), half(1.0)) * lightClamped * mix(half(1.0), half(0.45), paleMatte);
            half3 lightTint = mix(half3(1.0), half3(1.11, 1.04, 0.90), sunSide * half(0.68))
                            * mix(half3(1.0), half3(0.84, 0.94, 1.10), shadeSide * half(0.46));
            land = albedo * illumination * lightTint;
            half landLuma = lumaH(land);
            half landMax = max(land.r, max(land.g, land.b));
            half landSat = (landMax - min(land.r, min(land.g, land.b))) / max(landMax, half(0.001));
            half vibranceGain = half(1.0) + (half(0.24) * (half(1.0) - landSat * half(0.45)) + half(0.08) * grass)
                              * (half(1.0) - paleMatte * half(0.88)) * lightClamped;
            land = clamp(mix(half3(landLuma), land, vibranceGain), half3(0.0), half3(1.0));

            if (u_terrainHighlights > 0.5 && lightStr > half(0.01) && (paleMatte > half(0.01) || cliff > half(0.01))) {
              half facetSpec = tPow36(max(dot(normal, halfSun), half(0.0)));
              half rockEdge = cliff * smoothstep(half(0.05), half(0.22), reliefLight) * half(0.09);
              half snowGlint = paleMatte * smoothstep(half(0.62), half(0.92), detail.x) * detailFade * half(0.065);
              land += half3(0.96, 0.97, 1.0) * facetSpec * (snowGlint + rockEdge) * lightClamped * (half3(1.0) - land);
            }

            half wetGround = (half(1.0) - smoothstep(half(0.0), half(3.5), max(-coastDistance, half(0.0))))
                           * (half(1.0) - water) * half(u_wetStrength);
            if (wetGround > half(0.005)) {
              land *= half(1.0) - wetGround * half(0.115);
              land = mix(half3(lumaH(land)), land, half(1.0) + wetGround * half(0.10));
              if (u_terrainHighlights > 0.5) {
                half groundSpec = tPow26(max(dot(normal, halfSun), half(0.0))) * wetGround;
                land += half3(0.88, 0.91, 0.94) * groundSpec * half(0.26) * lightStr;
              }
            }

            if (u_skipLavaSpill < 0.5 && lavaHere < half(0.998)) {
              half lavaOuter = (lavaAtM(world + float2(14.0, 0.0)) + lavaAtM(world - float2(14.0, 0.0))
                              + lavaAtM(world + float2(0.0, 14.0)) + lavaAtM(world - float2(0.0, 14.0))) * half(0.25);
              if (lavaOuter > half(0.005) || lavaHere > half(0.005)) {
                half lavaInner = (lavaAtM(world + float2(6.5, 0.0)) + lavaAtM(world - float2(6.5, 0.0))
                                + lavaAtM(world + float2(0.0, 6.5)) + lavaAtM(world - float2(0.0, 6.5))) * half(0.25);
                half pulse = half(0.88 + 0.12 * sin(u_time * 1.05 + dot(world, float2(0.015, 0.019))));
                half glow = clamp(lavaInner * half(0.66) + lavaOuter * half(0.34), half(0.0), half(1.0)) * (half(1.0) - lavaHere) * pulse;
                land += half3(1.0, 0.34, 0.04) * glow * half(0.48) * lightStr * (half3(1.0) - land);
              }
            }
          }

          half3 wet = origRgb;
          if (water > half(0.002)) {
            half cDist = max(coastDistance, half(0.0));
            half depth = smoothstep(half(0.0), half(4.4), cDist);
            half shallow = (half(1.0) - smoothstep(half(0.18), half(2.2), cDist)) * smoothstep(half(0.05), half(0.42), cDist);
            half offshore = smoothstep(half(0.10), half(1.55), cDist);
            half activeWave = min(half(u_waveStrength), half(1.0));
            half3 wn = normalize(half3(-waterSlopeM(world, u_time, rwppWorldPerPixel) * half(u_waveStrength), half(1.0)));

            half origLuma = lumaH(origRgb);
            half3 base = clamp(mix(half3(origLuma), origRgb, mix(half(1.04), half(1.14), offshore)), half3(0.0), half3(1.0));
            base *= mix(half3(0.90, 1.06, 1.10), half3(0.70, 0.90, 1.14), depth) * mix(half(1.02), half(0.94), depth);
            half diffuse = dot(wn, sun) - sun.z;
            wet = base * (half(1.0) + diffuse * half(0.92) * offshore);

            if (shallow > half(0.008) && activeWave > half(0.01)) {
              half caust = waterCausticsM(world, u_time, worldPixel);
              wet += half3(0.44, 0.68, 0.76) * caust * shallow * half(0.22) * lightStr * activeWave;
            }

            half omz = half(1.0) - wn.z;
            half fresnel = (half(0.025) + half(0.34) * omz * omz * omz) * offshore;
            wet = mix(wet, half3(0.60, 0.78, 0.96), fresnel * lightClamped);

            half ndh = max(dot(wn, halfSun), half(0.0));
            half broadSpec = tPow24(ndh) * half(0.09);
            half crispSpec = half(0.0);
            if (ndh > half(0.90)) {
              half c4 = broadSpec * half(11.1111);
              half c72 = c4 * c4 * c4;
              half ndh2 = ndh * ndh; half ndh4 = ndh2 * ndh2; half ndh8 = ndh4 * ndh4; half ndh16 = ndh8 * ndh8;
              half breakup = smoothstep(half(0.24), half(0.78), waterNoiseM(world * 0.044 + float2(-u_time * 0.026, u_time * 0.015)).x);
              crispSpec = c72 * ndh16 * (half(0.08) + half(0.92) * breakup) * half(0.36);
            }
            wet += half3(0.98, 0.95, 0.88) * (broadSpec + crispSpec) * offshore * lightStr * activeWave;

            half surfBand = smoothstep(half(0.06), half(0.22), cDist) * (half(1.0) - smoothstep(half(0.24), half(0.68), cDist));
            if (surfBand > half(0.008) && activeWave > half(0.01)) {
              half foamNoise = waterNoiseM(world * 0.068 + float2(u_time * 0.018, -u_time * 0.014)).x;
              half lap = half(0.5 + 0.5 * sin(float(cDist) * 11.0 - u_time * 1.35 + float(foamNoise) * 3.4));
              half foam = surfBand * smoothstep(half(0.56), half(0.88), lap * half(0.65) + foamNoise * half(0.50)) * half(0.22) * activeWave;
              wet = mix(wet, half3(0.84, 0.88, 0.90), foam);
            }
          }

          half3 shaded = mix(land, wet, water);
          if (lavaHere > half(0.004)) {
            half3 flowA = waterNoiseM(world * 0.024 + float2(u_time * 0.024, -u_time * 0.015));
            half heat = half(0.5 + 0.5 * sin(dot(world, float2(0.078, 0.058)) + float(flowA.x) * 2.8 - u_time * 0.84));
            half molten = smoothstep(half(0.16), half(0.84), heat);
            half core = smoothstep(half(0.58), half(0.94), heat * half(0.75) + flowA.x * half(0.30));
            half radiant = smoothstep(half(0.06), half(0.48), lumaH(origRgb));
            half3 hot = origRgb * mix(half(0.88), half(1.04), molten);
            hot += (half3(1.0, 0.32, 0.02) * (half(0.18) + half(0.30) * molten) + half3(1.0, 0.58, 0.08) * core * half(0.20))
                 * radiant * (half3(1.0) - hot);
            hot = min(hot, half3(1.0, 0.84, 0.42));
            shaded = mix(shaded, hot, lavaHere);
          }

          return half4(shaded * raw.a, raw.a);
        }
    """.trimIndent()

    private val POST_MOBILE_CORE: String = """
        uniform shader u_texture;
        uniform shader u_sceneMaterials;
        uniform shader u_spriteCoverage;
        uniform float2 rwppSize_u_texture;
        uniform float2 rwppWorldOrigin;
        uniform float2 rwppWorldPerPixel;
        uniform float u_sunStrength;
        uniform float u_postSSR;
        uniform float u_postTraceSteps;
        uniform float u_surfaceHighlights;
        uniform float u_dynamicBloom;
        uniform float u_wetStrength;
        uniform float u_time;
        uniform float u_atmosphereMood;
        uniform float u_weatherMode;
        uniform float u_dynLightCount;
        uniform float u_separateSpriteCoverage;
        uniform float2 u_cameraWorldOrigin;
        uniform float2 u_worldPerUv;
        uniform float2 u_mapWorldSize;
        uniform float4 u_dynLightPos0;
        uniform float4 u_dynLightPos1;
        uniform float4 u_dynLightPos2;
        uniform float4 u_dynLightPos3;
        uniform float4 u_dynLightPos4;
        uniform float4 u_dynLightPos5;
        uniform float4 u_dynLightCol0;
        uniform float4 u_dynLightCol1;
        uniform float4 u_dynLightCol2;
        uniform float4 u_dynLightCol3;
        uniform float4 u_dynLightCol4;
        uniform float4 u_dynLightCol5;

        half lumaP(half3 c) { return dot(c, half3(0.2126, 0.7152, 0.0722)); }

        half3 sampleWorldPx(float2 px, float2 maxPx) {
          return u_texture.eval(clamp(px, float2(0.5), maxPx)).rgb;
        }

        float postHashM(float2 p) {
          float3 q = fract(float3(p.xyx) * 0.1031);
          q += dot(q, q.yzx + 33.33);
          return fract((q.x + q.y) * q.z);
        }

        float postNoiseM(float2 p) {
          float2 i = floor(p), f = fract(p);
          float2 u = f * f * (3.0 - 2.0 * f);
          float a = postHashM(i), b = postHashM(i + float2(1.0, 0.0));
          float c = postHashM(i + float2(0.0, 1.0)), d = postHashM(i + float2(1.0, 1.0));
          return mix(mix(a, b, u.x), mix(c, d, u.x), u.y);
        }

        half3 materialAtPx(float2 px) {
          half2 tags = u_sceneMaterials.eval(px).rg;
          if (u_separateSpriteCoverage > 0.5) {
            half cov = u_spriteCoverage.eval(px).a;
            return mix(half3(tags, half(0.0)), half3(0.0, 0.5, 1.0), cov);
          }
          return half3(tags, half(0.0));
        }

        half3 sceneReflectionM(float2 px, half2 direction, float2 maxPx, out half confidence) {
          float2 baseRay = float2(-0.707107, -0.707107);
          float2 dirF = float2(direction);
          float2 blended = dot(dirF, dirF) > 0.001225 ? mix(baseRay, normalize(dirF), 0.48) : baseRay;
          float2 rayPx = normalize(blended) / max(rwppWorldPerPixel, float2(0.001));
          float maxSteps = min(u_postTraceSteps, 4.0);
          half invSteps = half(1.0 / (maxSteps + 1.0));
          half3 color = half3(0.0);
          half sum = half(0.0);
          for (int i = 1; i <= 4; i++) {
            float n = float(i);
            if (n > maxSteps) break;
            float2 samplePx = px + rayPx * (4.2 * n + 0.9 * n * n);
            if (samplePx.x < 0.0 || samplePx.y < 0.0 || samplePx.x > maxPx.x || samplePx.y > maxPx.y) break;
            half3 target = materialAtPx(samplePx);
            half hit = max(target.b, target.r);
            half weight = smoothstep(half(0.2), half(0.8), hit) * (half(1.0) - half(n) * invSteps);
            if (weight > half(0.0)) {
              color += sampleWorldPx(samplePx, maxPx) * weight;
              sum += weight;
              if (sum >= half(1.35)) break;
            }
          }
          confidence = clamp(sum * half(0.95), half(0.0), half(1.0));
          return sum > half(0.001) ? color / sum : half3(0.0);
        }

        half3 chromaticBloomColorM(half3 c, half l) {
          half maxCh = max(c.r, max(c.g, c.b));
          if (maxCh <= half(0.76)) return half3(0.0);
          half minCh = min(c.r, min(c.g, c.b));
          half sat = (maxCh - minCh) / max(maxCh, half(0.001));
          half flatGreenPenalty = (c.g >= maxCh - half(0.01) && max(c.r, c.b) < half(0.22))
            ? smoothstep(half(0.80), half(0.94), c.g) : half(1.0);
          half chromaEnergy = max(maxCh - half(0.76), half(0.0)) * smoothstep(half(0.42), half(0.80), sat) * half(1.85) * flatGreenPenalty;
          half hotEnergy = max(l - half(0.88), half(0.0)) * half(0.45);
          half energy = max(chromaEnergy, hotEnergy);
          if (energy <= half(0.001)) return half3(0.0);
          half3 normC = c / max(maxCh, half(0.001));
          half3 vividHue = mix(normC, normC * normC, half(0.48));
          half vhMax = max(vividHue.r, max(vividHue.g, vividHue.b));
          vividHue /= max(vhMax, half(0.001));
          return vividHue * energy;
        }

        half3 chromaticBloomTapPx(float2 px, float2 maxPx) {
          half3 c = sampleWorldPx(px, maxPx);
          if (max(c.r, max(c.g, c.b)) <= half(0.76)) return half3(0.0);
          return chromaticBloomColorM(c, lumaP(c));
        }

        half3 evalDynamicLightM(
          float2 uv, float2 worldPos, half3 normal, half water, half wetGround, half unit,
          float4 lightPos, float4 lightCol, half moodBoost
        ) {
          float radius = lightPos.z;
          if (lightPos.w <= 0.001 || radius <= 1.0) return half3(0.0);
          float2 delta = (uv - lightPos.xy) * u_worldPerUv;
          float distSq = dot(delta, delta);
          if (distSq >= radius * radius) return half3(0.0);
          float dist = sqrt(distSq);
          half ratio = half(dist / radius);
          half t = half(1.0) - ratio;
          half atten = t * t / (half(1.0) + ratio * ratio * half(1.85));
          half strength = atten * half(lightPos.w) * moodBoost;
          half3 ldir = normalize(half3(half(-delta.x), half(-delta.y), half(max(18.0, radius * 0.35))));
          half ndl = half(0.72) + half(0.42) * max(dot(normal, ldir), half(0.0));
          half waveSparkle = half(1.0);
          half nh = max(dot(normal, normalize(ldir + half3(0.0, 0.0, 1.0))), half(0.0));
          half nh2 = nh * nh; half nh4 = nh2 * nh2;
          half spec = nh4 * nh4 * nh2;
          if (water > half(0.1) || wetGround > half(0.05)) {
            half ripple = half(0.5 + 0.5 * sin(dot(worldPos, float2(0.16, 0.11)) + u_time * 2.6));
            waveSparkle = half(1.0) + (water * half(0.56) + wetGround * half(0.34)) * (half(0.35) + half(0.65) * ripple + spec * half(0.65));
          }
          half unitGain = half(0.26) + spec * half(0.18);
          half surfaceGain = mix(ndl * waveSparkle * half(0.46), unitGain, unit);
          return half3(lightCol.rgb) * (strength * surfaceGain);
        }

        half3 accumulateDynamicLightsM(float2 uv, float2 worldPos, half3 normal, half water, half wetGround, half unit) {
          half moodBoost = u_atmosphereMood > 2.5 ? half(1.55) : (u_atmosphereMood > 0.5 && u_atmosphereMood < 1.5 ? half(1.15) : half(0.82));
          half3 total = half3(0.0);
          if (u_dynLightCount > 0.5) total += evalDynamicLightM(uv, worldPos, normal, water, wetGround, unit, u_dynLightPos0, u_dynLightCol0, moodBoost);
          if (u_dynLightCount > 1.5) total += evalDynamicLightM(uv, worldPos, normal, water, wetGround, unit, u_dynLightPos1, u_dynLightCol1, moodBoost);
          if (u_dynLightCount > 2.5) total += evalDynamicLightM(uv, worldPos, normal, water, wetGround, unit, u_dynLightPos2, u_dynLightCol2, moodBoost);
          if (u_dynLightCount > 3.5) total += evalDynamicLightM(uv, worldPos, normal, water, wetGround, unit, u_dynLightPos3, u_dynLightCol3, moodBoost);
          if (u_dynLightCount > 4.5) total += evalDynamicLightM(uv, worldPos, normal, water, wetGround, unit, u_dynLightPos4, u_dynLightCol4, moodBoost);
          if (u_dynLightCount > 5.5) total += evalDynamicLightM(uv, worldPos, normal, water, wetGround, unit, u_dynLightPos5, u_dynLightCol5, moodBoost);
          return total;
        }

        half rainRippleLayerM(float2 worldPos, float scale, float speed, float seed) {
          float2 g = worldPos * scale;
          float2 id = floor(g);
          float2 f = fract(g) - 0.5;
          float h = postHashM(id + float2(seed, seed * 1.7));
          float phase = fract(u_time * speed + h);
          float2 center = (float2(postHashM(id + float2(17.1, 3.7)), postHashM(id + float2(9.3, 23.5))) - 0.5) * 0.48;
          float d = length(f - center);
          float ring = smoothstep(0.06, 0.0, abs(d - phase * 0.42)) * (1.0 - phase) * (1.0 - phase);
          return half(ring * step(0.32, h));
        }

        half rainStreakLayerM(float2 pos, float scaleX, float scaleY, float speed, float seed) {
          float2 slanted = float2(pos.x + pos.y * 0.24, pos.y);
          float2 p = float2(slanted.x * scaleX, slanted.y * scaleY - u_time * speed);
          float2 id = floor(p);
          float2 f = fract(p);
          float h = postHashM(id + float2(seed, seed * 2.3));
          float xDist = abs(f.x - (0.25 + 0.5 * h));
          float core = smoothstep(0.065, 0.0, xDist);
          float tail = smoothstep(0.0, 0.28, f.y) * smoothstep(0.95, 0.22, f.y);
          return half(core * tail * step(0.68, h));
        }

        half snowFlakeLayerM(float2 pos, float scale, float speed, float seed) {
          float2 p = pos * scale;
          p.y -= u_time * speed;
          p.x += sin(u_time * 0.85 + floor(p.y) * 0.7 + seed) * 0.32;
          float2 id = floor(p);
          float2 f = fract(p) - 0.5;
          float h = postHashM(id + float2(seed, seed * 1.9));
          float2 off = (float2(postHashM(id + float2(4.1, 11.3)), postHashM(id + float2(19.7, 5.2))) - 0.5) * 0.55;
          float d = length(f - off);
          return half(smoothstep(0.14, 0.03, d) * step(0.76, h));
        }

        half3 applyWeatherM(half3 color, float2 screenNorm, float2 worldPos, half water, half wetGround) {
          if (u_weatherMode < 0.5) return color;
          if (u_weatherMode < 1.5) {
            float2 cp = worldPos * 0.0022 + float2(u_time * 0.022, u_time * 0.011);
            float c1 = postNoiseM(cp);
            float c2 = postNoiseM(cp * 2.15 + float2(7.3, -4.1));
            half cloud = half(smoothstep(0.46, 0.82, c1 * 0.68 + c2 * 0.32));
            return mix(color, color * half3(0.76, 0.81, 0.90), cloud * half(0.42));
          }
          if (u_weatherMode < 2.5) {
            half3 outColor = mix(color, color * half3(0.86, 0.91, 0.97), half(0.22));
            half wetMask = clamp(water + wetGround * half(0.75), half(0.0), half(1.0));
            if (wetMask > half(0.04)) {
              half rip = rainRippleLayerM(worldPos, 0.042, 0.92, 1.3) + rainRippleLayerM(worldPos, 0.068, 1.18, 5.7) * half(0.72);
              outColor += half3(0.62, 0.74, 0.84) * rip * wetMask * half(0.26);
            }
            half streaks = rainStreakLayerM(worldPos, 0.055, 0.013, 2.4, 2.1) * half(0.16)
                         + rainStreakLayerM(worldPos, 0.095, 0.021, 3.3, 8.4) * half(0.11);
            return outColor + half3(0.70, 0.80, 0.90) * streaks;
          }
          if (u_weatherMode < 3.5) {
            half3 outColor = mix(color, half3(0.78, 0.84, 0.92), half(0.05));
            half flakes = snowFlakeLayerM(worldPos, 0.032, 0.65, 3.1) * half(0.48)
                        + snowFlakeLayerM(worldPos, 0.058, 0.45, 11.7) * half(0.30);
            return outColor + half3(0.92, 0.96, 1.0) * flakes * (half3(1.0) - outColor * half(0.5));
          }
          float2 ep = worldPos * 0.036 + float2(-u_time * 0.22, u_time * 0.58);
          ep.x += sin(ep.y * 0.6 + u_time * 1.3) * 0.35;
          float2 id = floor(ep);
          float2 f = fract(ep) - 0.5;
          float h = postHashM(id + float2(13.7, 4.9));
          float2 off = (float2(postHashM(id + float2(2.3, 8.1)), postHashM(id + float2(14.5, 6.7))) - 0.5) * 0.62;
          float d = length(f - off);
          half ember = half(smoothstep(0.11, 0.015, d) * step(0.84, h) * (0.55 + 0.45 * sin(u_time * 4.5 + h * 25.0)));
          half3 emberColor = mix(half3(1.0, 0.38, 0.06), half3(1.0, 0.78, 0.24), half(fract(h * 13.0)));
          half edgeHaze = half(smoothstep(0.32, 0.98, length(screenNorm - 0.5)));
          half3 outColor = mix(color, color * half3(1.04, 0.95, 0.88), edgeHaze * half(0.18));
          return outColor + emberColor * ember * half(0.85);
        }

        half3 applySelectiveVibranceM(half3 color, half amount) {
          half l = lumaP(color);
          half maxCh = max(color.r, max(color.g, color.b));
          half minCh = min(color.r, min(color.g, color.b));
          half sat = (maxCh - minCh) / max(maxCh, half(0.001));
          half gain = half(1.0) + amount * (half(1.0) - sat * half(0.45));
          return clamp(mix(half3(l), color, gain), half3(0.0), half3(1.0));
        }

        half3 applyAtmosphereMoodM(half3 color, float2 screenNorm, half spriteCoverage, half sunlight) {
          half vig = half(1.0 - smoothstep(0.52, 1.14, length(screenNorm - 0.5)) * 0.06);
          half l = lumaP(color);
          if (u_atmosphereMood < 0.5) {
            half sunFactor = clamp(sunlight, half(0.0), half(1.5));
            half envMask = half(1.0) - smoothstep(half(0.58), half(0.84), l);
            half3 split = mix(half3(0.98, 1.01, 1.045), half3(1.06, 1.035, 0.96), smoothstep(half(0.16), half(0.72), l));
            half3 envBase = color * mix(half3(1.0), split, envMask);
            half3 worldGraded = applySelectiveVibranceM(envBase, half(0.24) * sunFactor * envMask) * vig;
            return mix(worldGraded, color, spriteCoverage);
          }
          if (u_atmosphereMood < 1.5) {
            half3 graded = applySelectiveVibranceM(
              color * mix(half3(0.76, 0.78, 0.94), half3(1.15, 0.97, 0.76), smoothstep(half(0.14), half(0.78), l)),
              half(0.10)
            );
            half sunWash = half(clamp(1.0 - length(screenNorm - float2(0.08, 0.08)) * 0.95, 0.0, 1.0));
            graded += half3(0.11, 0.06, 0.015) * sunWash * (half3(1.0) - graded);
            graded *= mix(half(1.0), vig, half(0.85));
            return mix(graded, mix(color, graded, half(0.62)), spriteCoverage);
          }
          if (u_atmosphereMood < 2.5) {
            half3 desat = mix(half3(l), color, half(0.84));
            half3 graded = desat * half3(0.89, 0.94, 1.01) * mix(half(1.0), vig, half(0.9));
            return mix(graded, mix(color, graded, half(0.55)), spriteCoverage);
          }
          half3 moon = mix(half3(l), color, half(0.78)) * half3(0.45, 0.56, 0.78);
          moon = max(moon, half3(0.025, 0.035, 0.060) * smoothstep(half(0.02), half(0.18), l));
          half nightVig = half(1.0 - smoothstep(0.38, 1.05, length(screenNorm - 0.5)) * 0.20);
          half3 graded = moon * nightVig;
          return mix(graded, mix(color * half3(0.66, 0.74, 0.90), graded, half(0.45)), spriteCoverage);
        }

        half4 rwppLightWorldMobile(float2 px) {
          float2 maxPx = rwppSize_u_texture - float2(0.5);
          float2 uv = clamp(px / rwppSize_u_texture, float2(0.0), float2(1.0));
          float2 worldPos = u_cameraWorldOrigin + uv * u_worldPerUv;
          half3 center = sampleWorldPx(px, maxPx);
          // Keep off-map borders pure black across all moods/weather and skip post ALU on void pixels.
          if ((worldPos.x < 0.0 || worldPos.y < 0.0 || worldPos.x > u_mapWorldSize.x || worldPos.y > u_mapWorldSize.y)
              && max(center.r, max(center.g, center.b)) <= half(0.015)) {
            return half4(0.0, 0.0, 0.0, 1.0);
          }
          half3 sourceCenter = center;
          half3 tag = materialAtPx(px);
          half spriteCoverage = clamp(tag.b, half(0.0), half(1.0));
          half rainWet = (u_weatherMode > 1.5 && u_weatherMode < 2.5) ? half(0.38 * u_wetStrength) : half(0.0);

          // Unified 4-tap cardinal neighborhood (1.5px in capped frame space): feeds surface normal,
          // local exposure, CAS sharpening, and inner bloom with 4 fewer full-res fetches per pixel.
          half3 north = sampleWorldPx(px + float2(0.0, -1.5), maxPx);
          half3 south = sampleWorldPx(px + float2(0.0,  1.5), maxPx);
          half3 east  = sampleWorldPx(px + float2( 1.5, 0.0), maxPx);
          half3 west  = sampleWorldPx(px + float2(-1.5, 0.0), maxPx);
          half4 neighborLuma = half4(lumaP(north), lumaP(south), lumaP(east), lumaP(west));

          half landMask = half(1.0) - spriteCoverage;
          half water = clamp(tag.r, half(0.0), half(1.0)) * landMask;
          half dryLand = (half(1.0) - water) * landMask;
          half coast = (tag.g - half(0.5)) * half(12.0);
          half coastalWet = (half(1.0) - smoothstep(half(0.0), half(3.4), max(-coast, half(0.0)))) * dryLand * half(u_wetStrength);
          half wetGround = max(coastalWet, rainWet * dryLand);
          bool reflective = u_postSSR > 0.5 && wetGround > half(0.04) && water < half(0.05);
          bool needSurface = spriteCoverage < half(0.998) && (u_surfaceHighlights > 0.5 || reflective);

          half3 surfaceNormal = half3(0.0, 0.0, 1.0);
          if (needSurface || u_dynLightCount > 0.5) {
            half2 grad = half2(neighborLuma.w - neighborLuma.z, neighborLuma.x - neighborLuma.y);
            surfaceNormal = normalize(half3(grad * half(1.25), half(1.0)));
          }
          if (needSurface) {
            if (u_surfaceHighlights > 0.5) {
              half3 halfSun = half3(-0.261953, -0.261953, 0.928849);
              half cLuma = lumaP(center);
              half brightSurface = smoothstep(half(0.06), half(0.55), cLuma);
              half chroma = max(center.r, max(center.g, center.b)) - min(center.r, min(center.g, center.b));
              half mineralSheen = (half(1.0) - smoothstep(half(0.05), half(0.22), chroma)) * smoothstep(half(0.24), half(0.72), cLuma);
              half dryGroundGloss = mineralSheen * (half(1.0) - water) * landMask * half(0.11);
              half gloss = (wetGround * half(0.54) + dryGroundGloss) * brightSurface;
              half ndh = max(dot(surfaceNormal, halfSun), half(0.0));
              half s2 = ndh * ndh; half s4 = s2 * s2; half s8 = s4 * s4;
              half spec = s8 * s4 * s2 * ndh;
              half3 specColor = u_atmosphereMood > 0.5 && u_atmosphereMood < 1.5
                ? half3(1.0, 0.86, 0.62)
                : (u_atmosphereMood > 2.5 ? half3(0.68, 0.80, 0.98) : half3(0.98, 0.94, 0.84));
              center += specColor * spec * gloss * half(0.44 * u_sunStrength);
            }
            if (reflective) {
              half hit;
              half2 reflDir = reflect(half3(0.0, 0.0, -1.0), surfaceNormal).xy;
              half3 reflection = sceneReflectionM(px, reflDir, maxPx, hit);
              center = mix(center, reflection, clamp(wetGround * half(0.24) * hit, half(0.0), half(0.28)));
            }
          }

          half centerLuma = lumaP(center);
          half neighborhoodLuma = (neighborLuma.x + neighborLuma.y + neighborLuma.z + neighborLuma.w) * half(0.25);
          half contrastLuma = centerLuma + half(0.22) * centerLuma * (half(1.0) - centerLuma) * (half(2.0) * centerLuma - half(1.0));
          half edge = centerLuma - neighborhoodLuma;
          half edgeWeight = smoothstep(half(0.012), half(0.10), abs(edge));
          half sharpenedLuma = contrastLuma + clamp(edge, half(-0.06), half(0.06)) * half(0.15) * edgeWeight;

          half sunlight = half(clamp(u_sunStrength, 0.0, 3.0));
          half3 bloomColor = half3(0.0);
          if (u_dynamicBloom > 0.5) {
            // Reused cardinal ring (0 extra fetches) + single 4-tap rotated halo ring (saves 4 fetches/px).
            half3 innerBloom = chromaticBloomColorM(north, neighborLuma.x)
                             + chromaticBloomColorM(south, neighborLuma.y)
                             + chromaticBloomColorM(east,  neighborLuma.z)
                             + chromaticBloomColorM(west,  neighborLuma.w);
            float2 rA = float2(5.2, 2.2);
            float2 rB = float2(-2.2, 5.2);
            half3 outerBloom = chromaticBloomTapPx(px + rA, maxPx)
                             + chromaticBloomTapPx(px - rA, maxPx)
                             + chromaticBloomTapPx(px + rB, maxPx)
                             + chromaticBloomTapPx(px - rB, maxPx);
            half3 halo = innerBloom * half(0.032) + outerBloom * half(0.145);
            half bloomScale = u_atmosphereMood > 2.5 ? max(sunlight, half(0.85)) * half(1.40) : max(sunlight, half(0.45));
            half3 rawBloom = min(halo * bloomScale, half3(0.20));
            half smokeSafe = smoothstep(half(0.03), half(0.16), centerLuma);
            half3 neutralCap = min(half3(lumaP(rawBloom)), half3(0.09));
            bloomColor = mix(neutralCap, rawBloom, smokeSafe);
            if (spriteCoverage > half(0.004)) {
              half bMax = max(bloomColor.r, max(bloomColor.g, bloomColor.b));
              half bMin = min(bloomColor.r, min(bloomColor.g, bloomColor.b));
              half bSat = (bMax - bMin) / max(bMax, half(0.001));
              half emissiveSpill = smoothstep(half(0.55), half(0.82), bSat) * smoothstep(half(0.05), half(0.14), bMax) * half(0.45);
              bloomColor = mix(bloomColor, bloomColor * emissiveSpill, spriteCoverage);
            }
          }

          half exposed = clamp(sharpenedLuma, half(0.0), half(1.0));
          half exposure = half(1.0) + (sunlight - half(0.45)) * half(0.30);
          half baseLuma = exposed * exposure / (half(1.0) + exposed * (exposure - half(1.0)));
          half sourceMax = max(center.r, max(center.g, center.b));
          half scale = min(baseLuma / max(centerLuma, half(0.001)), half(1.0) / max(sourceMax, half(0.001)));
          half3 detailed = centerLuma > half(0.001) ? center * scale : half3(baseLuma);
          detailed = mix(detailed, sourceCenter, spriteCoverage);

          // Contrast-Adaptive Sharpening reusing the 4 cardinal taps (0 extra fetches!).
          half zoomOutT = half(smoothstep(900.0, 2200.0, max(u_worldPerUv.x, u_worldPerUv.y)));
          half3 casMin = min(sourceCenter, min(min(north, south), min(east, west)));
          half3 casMax = max(sourceCenter, max(max(north, south), max(east, west)));
          half3 casAmp = sqrt(clamp(min(casMin, half3(1.0) - casMax) / max(casMax, half3(0.001)), half3(0.0), half3(1.0)));
          half casPeak = mix(mix(half(0.16), half(0.30), zoomOutT), mix(half(0.22), half(0.44), zoomOutT), spriteCoverage);
          half3 casW = -casAmp * (casPeak * half(0.20));
          half3 casSharpened = (sourceCenter + (north + south + east + west) * casW) / max(half3(1.0) + half(4.0) * casW, half3(0.25));
          detailed = clamp(detailed + clamp(casSharpened - sourceCenter, half3(-0.14), half3(0.14)), half3(0.0), half3(1.0));

          detailed += bloomColor * (half3(1.0) - detailed * half(0.86));
          detailed = applyAtmosphereMoodM(detailed, uv, spriteCoverage, sunlight);
          if (u_dynLightCount > 0.5) {
            half3 dyn = accumulateDynamicLightsM(uv, worldPos, surfaceNormal, water, wetGround, spriteCoverage);
            detailed += dyn * (half3(1.0) - detailed * half(0.82));
          }
          if (u_weatherMode > 0.5) {
            detailed = applyWeatherM(detailed, uv, worldPos, water, wetGround);
          }
          return half4(clamp(detailed, half3(0.0), half3(1.0)), half(1.0));
        }
    """.trimIndent()

    val POST_MOBILE: String = POST_MOBILE_CORE + "\n" + """
        half4 main(float2 rwppPixel) {
          return rwppLightWorldMobile(rwppPixel);
        }
    """.trimIndent()

    val POST_DISPLACEMENT_MOBILE: String = POST_MOBILE_CORE
        .replace("rwppSize_u_texture", "rwppSize_screenBase")
        .replace(Regex("\\bu_texture\\b"), "screenBase") + "\n" + """
        uniform shader u_texture;
        uniform float u_offsetBy;

        half4 main(float2 rwppPixel) {
          half4 spriteColor = u_texture.eval(rwppPixel);
          float2 dispNorm = float2(spriteColor.xy) - float2(128.0 / 255.0);
          float2 pxOffset = (u_offsetBy * float(spriteColor.a)) * dispNorm * rwppSize_screenBase;
          float heatMask = clamp(1.0 - float(spriteColor.b), 0.0, 1.0);
          float2 heatPxOffset = float2(0.0);
          if (heatMask > 0.004) {
            float2 wPos = u_cameraWorldOrigin + (rwppPixel / rwppSize_screenBase) * u_worldPerUv;
            float tH = u_time;
            float n1 = postNoiseM(float2(wPos.x * 0.085, wPos.y * 0.060 + tH * 4.8));
            float n2 = postNoiseM(float2(wPos.x * 0.165 - tH * 1.1, wPos.y * 0.125 + tH * 8.2));
            float wX = sin(wPos.y * 0.28 + tH * 15.0 + n1 * 4.5) * 0.62 + (n2 - 0.5) * 0.95;
            float wY = cos(wPos.x * 0.22 + wPos.y * 0.10 + tH * 11.5 + n1 * 3.8) * 0.36 + (n1 - 0.5) * 0.55;
            float hPow = heatMask * (0.45 + 0.55 * heatMask);
            heatPxOffset = float2(wX * 3.8, wY * 2.2) * hPow / max(rwppWorldPerPixel, float2(0.001));
          }
          float2 maxPx = rwppSize_screenBase - float2(0.5);
          float2 offsetPx = clamp(rwppPixel + pxOffset + heatPxOffset, float2(0.5), maxPx);
          half4 lit = rwppLightWorldMobile(offsetPx);
          float2 uvOffset = pxOffset / rwppSize_screenBase;
          float dispMagSq = dot(uvOffset, uvOffset);
          if (dispMagSq > 0.00000144) {
            float dispMag = sqrt(dispMagSq);
            float2 prismPx = pxOffset * 0.16;
            half3 rawC = sampleWorldPx(offsetPx, maxPx);
            half rawR = sampleWorldPx(offsetPx + prismPx, maxPx).r;
            half rawB = sampleWorldPx(offsetPx - prismPx, maxPx).b;
            half rSample = clamp(rawR * clamp(lit.r / max(rawC.r, half(0.04)), half(0.25), half(2.2)), half(0.0), half(1.0));
            half bSample = clamp(rawB * clamp(lit.b / max(rawC.b, half(0.04)), half(0.25), half(2.2)), half(0.0), half(1.0));
            half prismWeight = half(smoothstep(0.0012, 0.012, dispMag) * 0.55);
            lit.r = mix(lit.r, rSample, prismWeight);
            lit.b = mix(lit.b, bSample, prismWeight);
            half rim = half(smoothstep(0.0025, 0.018, dispMag) * 0.11);
            lit.rgb = clamp(lit.rgb + half3(0.95, 0.88, 0.78) * rim * (half3(1.0) - lit.rgb), half3(0.0), half3(1.0));
          }
          return lit;
        }
    """.trimIndent()
}
