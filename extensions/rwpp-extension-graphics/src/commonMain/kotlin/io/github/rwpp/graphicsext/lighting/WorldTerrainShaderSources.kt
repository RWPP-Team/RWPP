/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.graphicsext.lighting

internal object WorldTerrainShaderSources {
    internal val VERTEX_SHADER = """
        #version 130
        varying vec4 v_color;
        varying vec2 v_texCoords;
        varying vec2 v_worldPosition;
        uniform vec2 u_cacheWorldOrigin;
        uniform vec2 u_cacheUvWorldScale;
        void main() {
          gl_Position = gl_ProjectionMatrix * gl_ModelViewMatrix * gl_Vertex;
          v_color = gl_Color;
          v_texCoords = vec2(gl_MultiTexCoord0);
          v_worldPosition = v_texCoords * u_cacheUvWorldScale + u_cacheWorldOrigin;
        }
    """.trimIndent()
    internal val FRAGMENT_SHADER =
        DesktopWorldWaterSurfaceEnhancements.FRAGMENT_SHADER.substringBefore("        void main()".trimStart()) + """
        // Mask RGBA: water coverage, signed coast distance, cliff marker, lava.
        uniform sampler2D u_terrainMask;
        uniform vec2 u_maskWorldScale;
        uniform vec2 u_maskExtent;
        uniform vec2 u_maskTexel;
        uniform vec2 u_maskWorldOrigin;
        uniform vec2 u_sourceTexel;
        uniform vec2 u_sourceExtent;
        uniform vec2 u_cacheUvWorldScale;
        uniform float u_cacheScale;
        uniform float u_lightStrength;
        uniform float u_waveStrength;
        uniform float u_wetStrength;
        uniform float u_terrainHighlights;
        uniform float u_skipLavaSpill;
        float luma(vec3 c) { return dot(c, vec3(0.2126,0.7152,0.0722)); }
        float tPow24(float x) { float x2=x*x; float x4=x2*x2; float x8=x4*x4; return x8*x8*x8; }
        float tPow26(float x) { float x2=x*x; float x4=x2*x2; float x8=x4*x4; return x8*x8*x8*x2; }
        float tPow36(float x) { float x2=x*x; float x4=x2*x2; float x8=x4*x4; float x16=x8*x8; return x16*x16*x4; }
        vec4 terrainMask(vec2 p) {
          vec2 uv = clamp((p-u_maskWorldOrigin) * u_maskWorldScale, u_maskTexel * 0.5,
                          u_maskExtent - u_maskTexel * 0.5);
          return texture2D(u_terrainMask, uv);
        }
        float lavaAt(vec2 p) {
          return clamp((terrainMask(p).a-0.5019608)*2.007874,0.0,1.0);
        }
        // Scene-space rays run after sprites have been drawn, in the full-world post pass.
        // Terrain cache blocks supply waves/material relief only, avoiding reflection seams.
        void main() {
          vec4 original = texture2D(u_texture,v_texCoords);
          vec2 world = v_worldPosition;
          vec4 tags = terrainMask(world);
          vec3 tag = tags.rgb;
          float lavaHere = clamp((tags.a-0.5019608)*2.007874,0.0,1.0);
          float water = clamp(tag.r,0.0,1.0);
          float coastDistance = (tag.g-0.5)*12.0;
          float cliff = 1.0-smoothstep(0.15,0.92,tag.b);
          // One shared sun direction for terrain, sprites and their down-right shadows.
          // Camera position, zoom and cache boundaries never alter the illumination direction.
          vec3 sun = vec3(-0.4898,-0.4898,0.7303);
          vec3 halfSun = vec3(-0.2738,-0.2738,0.9220);
          vec3 land = original.rgb;
          if (water < 0.999) {
          vec2 footprint = fwidth(world);
          float worldPixel = max(footprint.x,footprint.y);
          float detailFade = 1.0-smoothstep(3.0,10.0,worldPixel);
          float microFade = 1.0-smoothstep(1.2,4.6,worldPixel);
          float left = 0.0, right = 0.0, top = 0.0, bottom = 0.0;
          vec3 neighborhood = original.rgb;
          if (detailFade > 0.001) {
            // Step by at least 1.0 world pixel so cache rebuilds across bufferScale (1.0x/1.5x/2.0x)
            // keep identical relief, cavity, and neighborhood frequency with zero zoom lighting pop.
            float cacheStep = max(u_cacheScale,1.0);
            vec2 texel = u_sourceTexel*cacheStep;
            vec2 minSrc = u_sourceTexel*0.5;
            vec2 maxSrc = (u_sourceExtent.x>0.0001 ? u_sourceExtent : vec2(1.0))-minSrc;
            vec3 leftColor = texture2D(u_texture,clamp(v_texCoords-vec2(texel.x,0.0),minSrc,maxSrc)).rgb;
            vec3 rightColor = texture2D(u_texture,clamp(v_texCoords+vec2(texel.x,0.0),minSrc,maxSrc)).rgb;
            vec3 topColor = texture2D(u_texture,clamp(v_texCoords-vec2(0.0,texel.y),minSrc,maxSrc)).rgb;
            vec3 bottomColor = texture2D(u_texture,clamp(v_texCoords+vec2(0.0,texel.y),minSrc,maxSrc)).rgb;
            left = luma(leftColor); right = luma(rightColor);
            top = luma(topColor); bottom = luma(bottomColor);
            neighborhood = (leftColor+rightColor+topColor+bottomColor)*0.25;
          }
          float interior = smoothstep(0.15,1.15,abs(coastDistance));
          float center = luma(original.rgb);
          // Classify a small neighbourhood rather than individual grain pixels, keeping
          // material response stable across grass, soil, stone and pale matte snow.
          float chroma = max(neighborhood.r,max(neighborhood.g,neighborhood.b))-min(neighborhood.r,min(neighborhood.g,neighborhood.b));
          float paleMatte = smoothstep(0.48,0.78,luma(neighborhood))*(1.0-smoothstep(0.08,0.22,chroma));
          float grass = smoothstep(0.025,0.12,neighborhood.g-max(neighborhood.r,neighborhood.b));
          vec3 broad = waterNoise(world*0.006+vec2(19.3,7.6));
          vec3 detail = waterNoise(world*0.021+vec2(7.1,13.8));
          float roughness = mix(1.0,0.20,paleMatte);
          // Skip high-frequency procedural grain noise when zoomed out.
          vec3 grain = microFade > 0.001 ? waterNoise(world*0.072+vec2(3.7,29.4)) : vec3(0.5,0.0,0.0);
          vec2 slope = ((broad.yz*0.30+detail.yz*0.105+grain.yz*0.042*microFade)*roughness
              +vec2(right-left,bottom-top)*clamp(u_cacheScale,0.1,1.0)
                *mix(3.9,1.85,grass)*mix(1.0,0.34,paleMatte)*detailFade)*interior;
          slope *= mix(1.0,1.38,cliff);
          // The bank uses the shared world mask, so its light-facing lip and sheltered
          // contact edge continue across cache blocks without sampling another block.
          float bank = 1.0-smoothstep(0.0,1.7,abs(coastDistance));
          if (bank>0.001) {
            vec2 dx=vec2(4.0,0.0), dy=vec2(0.0,4.0);
            vec2 coastSlope=vec2(terrainMask(world+dx).g-terrainMask(world-dx).g,
                terrainMask(world+dy).g-terrainMask(world-dy).g);
            slope -= coastSlope*1.85*bank;
          }
          vec3 normal = normalize(vec3(-slope,1.0));
          float reliefLight = clamp(dot(normal,sun)-sun.z,-0.40,0.28);
          float variation = ((broad.x-0.5)*0.24+(detail.x-0.5)*0.055+(grain.x-0.5)*0.026*microFade)*roughness*interior;
          float cavity = clamp(luma(neighborhood)-center-0.010,0.0,0.14)
              *mix(1.45,0.62,grass)*(1.0-paleMatte*0.82)*mix(1.0,1.35,cliff)*detailFade*interior;
          // Crisp micro-detail refinement on stone/earth/grass without sharpening flat snow noise.
          float microEdge = clamp(center-luma(neighborhood),-0.08,0.08)*0.18*detailFade*interior*(1.0-paleMatte*0.85)*min(u_lightStrength,1.5);
          vec3 albedo = mix(original.rgb,neighborhood,mix(0.04,0.26,paleMatte)*interior*(1.0-cliff*0.55));
          albedo = clamp(albedo + vec3(microEdge), vec3(0.0), vec3(1.0));
          // Vibrant sunlit terrain & environment lighting: fresh sunlit grass, golden sand, rich rock/earth,
          // warm-key / clean sky-blue shadow split toning while keeping pale snow crisp and neutral.
          float sunDelta = (variation+reliefLight*0.96-cavity*0.88-bank*0.065)*u_lightStrength;
          float baseLift = mix(1.045,1.0,paleMatte);
          float illumination = clamp(baseLift+sunDelta,0.52,1.48);
          float sunSide = clamp(reliefLight*2.8,0.0,1.0)*min(u_lightStrength,1.4)*mix(1.0,0.35,paleMatte);
          float shadeSide = clamp(-reliefLight*2.6+cavity*3.2,0.0,1.0)*min(u_lightStrength,1.4)*mix(1.0,0.45,paleMatte);
          vec3 lightTint = mix(vec3(1.0),vec3(1.11,1.04,0.90),sunSide*0.68)
                         * mix(vec3(1.0),vec3(0.84,0.94,1.10),shadeSide*0.46);
          land = albedo*illumination*lightTint;
          float landLuma = luma(land);
          float landMax = max(land.r,max(land.g,land.b));
          float landSat = (landMax-min(land.r,min(land.g,land.b)))/max(landMax,0.001);
          float vibranceGain = 1.0 + (0.24*(1.0-landSat*0.45)+0.08*grass)*(1.0-paleMatte*0.88)*min(u_lightStrength,1.4);
          land = clamp(mix(vec3(landLuma),land,vibranceGain),vec3(0.0),vec3(1.0));
          // Subtle crystalline frost glints on sunlit snow and rocky mineral facets.
          if (u_terrainHighlights > 0.5 && u_lightStrength > 0.01 && (paleMatte > 0.01 || cliff > 0.01)) {
            float facetSpec = tPow36(max(dot(normal,halfSun),0.0));
            float snowSparkle = paleMatte*smoothstep(0.68,0.94,grain.x)*microFade*0.075;
            float rockEdge = cliff*smoothstep(0.05,0.22,reliefLight)*0.09;
            land += vec3(0.96,0.97,1.0)*facetSpec*(snowSparkle+rockEdge)*min(u_lightStrength,1.6)*(vec3(1.0)-land);
          }
          float wetGround = (1.0-smoothstep(0.0,3.5,max(-coastDistance,0.0)))*(1.0-water)*u_wetStrength;
          if (wetGround > 0.001) {
            // Porous wet shoreline earth darkens and gains a slight chroma richness + specular sheen.
            land *= 1.0-wetGround*0.115;
            land = mix(vec3(luma(land)),land,1.0+wetGround*0.10);
            float groundSpec = tPow26(max(dot(normal,halfSun),0.0))*wetGround;
            land += vec3(0.88,0.91,0.94)*groundSpec*0.26*u_lightStrength*u_terrainHighlights;
          }
          // Skip all 8-12 lava spill texture fetches on non-lava maps; on lava maps probe outer ring first.
          if (u_skipLavaSpill < 0.5 && lavaHere < 0.999) {
            float lavaOuter = (lavaAt(world+vec2(16.0,0.0))+lavaAt(world-vec2(16.0,0.0))
                +lavaAt(world+vec2(0.0,16.0))+lavaAt(world-vec2(0.0,16.0)))*0.25;
            float lavaInner = (lavaOuter > 0.001 || lavaHere > 0.001)
                ? (lavaAt(world+vec2(6.5,0.0))+lavaAt(world-vec2(6.5,0.0))
                  +lavaAt(world+vec2(0.0,6.5))+lavaAt(world-vec2(0.0,6.5)))*0.25
                : 0.0;
            if (lavaOuter + lavaInner > 0.001) {
              float lavaMid = (lavaAt(world+vec2(11.0,11.0))+lavaAt(world+vec2(-11.0,11.0))
                  +lavaAt(world+vec2(11.0,-11.0))+lavaAt(world-vec2(11.0,11.0)))*0.25;
              float pulse = 0.88+0.12*sin(u_time*1.05+dot(world,vec2(0.015,0.019)));
              float glow = clamp(lavaInner*0.56+lavaMid*0.28+lavaOuter*0.16,0.0,1.0)*(1.0-lavaHere)*pulse;
              land += vec3(1.0,0.34,0.04)*glow*0.48*u_lightStrength*(vec3(1.0)-land);
            }
          }
          }

          vec3 wet = original.rgb;
          if (water > 0.001) {
            vec2 wf = fwidth(world);
            float cDist = max(coastDistance,0.0);
            float depth = smoothstep(0.0,4.4,cDist);
            float shallow = (1.0-smoothstep(0.18,2.2,cDist))*smoothstep(0.05,0.42,cDist);
            float offshore = smoothstep(0.10,1.55,cDist);
            float activeWave = min(u_waveStrength,1.0);
            vec3 wn = normalize(vec3(-waterSlope(world,u_time,wf)*u_waveStrength,1.0));
            // Vivid sunlit coastal water: luminous turquoise-blue shallows deepening into rich
            // vibrant marine blue offshore, keeping full sunlit water color saturation.
            float origLuma = luma(original.rgb);
            vec3 base = clamp(mix(vec3(origLuma),original.rgb,mix(1.04,1.14,offshore)),vec3(0.0),vec3(1.0));
            vec3 shallowTint = vec3(0.90,1.06,1.10);
            vec3 deepTint = vec3(0.70,0.90,1.14);
            base *= mix(shallowTint,deepTint,depth)*mix(1.02,0.94,depth);
            float diffuse = dot(wn,sun)-sun.z;
            wet = base*(1.0+diffuse*0.92*offshore);
            // Shimmering seabed caustics in shallow water, scaled by waveStrength so still water stays calm.
            if (shallow > 0.002 && activeWave > 0.001) {
              float caust = waterCaustics(world,u_time,wf);
              wet += vec3(0.44,0.68,0.76)*caust*shallow*0.22*u_lightStrength*activeWave;
            }
            // Fresnel sky reflection on tilted wave facets (fast cubic multiply).
            float omz = 1.0-wn.z;
            float fresnel = (0.025+0.34*omz*omz*omz)*offshore;
            vec3 skyTint = vec3(0.60,0.78,0.96);
            wet = mix(wet,skyTint,fresnel*min(u_lightStrength,1.4));
            // Dual-lobe sun specular: warm broad sheen + crisp wind-broken water sparkles.
            float ndh = max(dot(wn,halfSun),0.0);
            float broadSpec = tPow24(ndh)*0.09;
            float crispSpec = 0.0;
            if (ndh > 0.90) {
              float c4 = broadSpec * 11.1111; // ndh^24
              float c72 = c4 * c4 * c4;
              float ndh2 = ndh * ndh;
              float ndh4 = ndh2 * ndh2;
              float ndh8 = ndh4 * ndh4;
              float ndh16 = ndh8 * ndh8;
              float breakup = smoothstep(0.24,0.78,waterNoise(world*0.044+vec2(-u_time*0.026,u_time*0.015)).x);
              crispSpec = c72 * ndh16 * (0.08+0.92*breakup)*0.36;
            }
            wet += vec3(0.98,0.95,0.88)*(broadSpec+crispSpec)*offshore*u_lightStrength*activeWave;
            // Delicate neutral-white lapping surf lace right along the shoreline shelf.
            float surfBand = smoothstep(0.06,0.22,cDist)*(1.0-smoothstep(0.24,0.68,cDist));
            if (surfBand > 0.002 && activeWave > 0.001) {
              float foamNoise = waterNoise(world*0.068+vec2(u_time*0.018,-u_time*0.014)).x;
              float lap = 0.5+0.5*sin(cDist*11.0-u_time*1.35+foamNoise*3.4);
              float foam = surfBand*smoothstep(0.56,0.88,lap*0.65+foamNoise*0.50)*0.22*activeWave;
              wet = mix(wet,vec3(0.84,0.88,0.90),foam);
            }
          }
          vec3 shaded = mix(land,wet,water);
          if (lavaHere > 0.001) {
            // Two-scale drifting molten convection seams beneath cooling dark basalt crust.
            vec3 flowA = waterNoise(world*0.024+vec2(u_time*0.024,-u_time*0.015));
            vec3 flowB = waterNoise(world*0.056+vec2(-u_time*0.018,u_time*0.021)+flowA.yz*0.4);
            float heat = 0.5+0.5*sin(dot(world,vec2(0.078,0.058))+flowA.x*2.6+flowB.x*1.2-u_time*0.84);
            float molten = smoothstep(0.16,0.84,heat);
            float core = smoothstep(0.58,0.94,heat*0.7+flowB.x*0.35);
            float radiant = smoothstep(0.06,0.48,luma(original.rgb));
            vec3 hot = original.rgb*mix(0.88,1.04,molten);
            hot += (vec3(1.0,0.32,0.02)*(0.18+0.30*molten)+vec3(1.0,0.58,0.08)*core*0.20)*radiant*(vec3(1.0)-hot);
            hot = min(hot,vec3(1.0,0.84,0.42));
            shaded = mix(shaded,hot,lavaHere);
          }
          gl_FragColor = vec4(shaded,original.a)*v_color;
        }
    """.trimIndent()


}
