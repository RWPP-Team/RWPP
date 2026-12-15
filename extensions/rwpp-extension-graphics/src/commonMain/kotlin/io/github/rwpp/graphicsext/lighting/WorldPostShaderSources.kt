/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.graphicsext.lighting

object WorldPostShaderSources {
    val FRAGMENT_SHADER: String = """
        #version 130
        varying vec4 v_color;
        varying vec2 v_texCoords;
        uniform sampler2D u_texture;
        uniform float u_sunStrength;
        uniform float u_materialPass;
        uniform float u_postSSR;
        uniform float u_postTraceSteps;
        uniform float u_surfaceHighlights;
        uniform float u_dynamicBloom;
        uniform float u_wetStrength;
        uniform float u_time;
        uniform float u_atmosphereMood;
        uniform float u_weatherMode;
        uniform float u_dynLightCount;
        uniform vec2 u_cameraWorldOrigin;
        uniform vec4 u_dynLightPos0;
        uniform vec4 u_dynLightPos1;
        uniform vec4 u_dynLightPos2;
        uniform vec4 u_dynLightPos3;
        uniform vec4 u_dynLightPos4;
        uniform vec4 u_dynLightPos5;
        uniform vec4 u_dynLightCol0;
        uniform vec4 u_dynLightCol1;
        uniform vec4 u_dynLightCol2;
        uniform vec4 u_dynLightCol3;
        uniform vec4 u_dynLightCol4;
        uniform vec4 u_dynLightCol5;
        uniform sampler2D u_sceneMaterials;
        uniform sampler2D u_spriteCoverage;
        uniform float u_separateSpriteCoverage;
        uniform vec2 u_spriteUvScale;
        uniform vec2 u_materialUvScale;
        uniform vec2 u_worldPerUv;
        uniform vec2 u_sceneExtent;

        vec3 sampleWorldFast(vec2 uv,vec2 halfTexel,vec2 maxUv) {
          return texture2D(u_texture,clamp(uv,halfTexel,maxUv)).rgb;
        }

        float luminance(vec3 color) {
          return dot(color, vec3(0.2126, 0.7152, 0.0722));
        }

        float postHash(vec2 p) {
          vec3 q=fract(vec3(p.xyx)*0.1031);
          q+=dot(q,q.yzx+33.33);
          return fract((q.x+q.y)*q.z);
        }

        float postNoise(vec2 p) {
          vec2 i=floor(p), f=fract(p);
          vec2 u=f*f*(3.0-2.0*f);
          float a=postHash(i), b=postHash(i+vec2(1.0,0.0));
          float c=postHash(i+vec2(0.0,1.0)), d=postHash(i+vec2(1.0,1.0));
          return mix(mix(a,b,u.x),mix(c,d,u.x),u.y);
        }

        vec3 materialAt(vec2 uv) {
          vec2 sceneUv=clamp(uv,vec2(0.0),u_sceneExtent);
          vec3 tags=texture2D(u_sceneMaterials,sceneUv*u_materialUvScale).rgb;
          if(u_separateSpriteCoverage>0.5) {
            float coverage=texture2D(u_spriteCoverage,sceneUv*u_spriteUvScale).a;
            tags=mix(vec3(tags.rg,0.0),vec3(0.0,0.5,1.0),coverage);
          }
          return tags;
        }

        vec3 sceneReflection(vec2 uv,vec2 worldPos,vec2 direction,float water,vec2 halfTexel,vec2 maxUv,out float confidence) {
          // Screen-space reflections are restricted to subtle wet coastal/rain sheen only;
          // open water omits planar SSR completely to prevent repeating/mirrored artifacts.
          vec2 baseRay=vec2(-0.707107,-0.707107);
          vec2 blended=dot(direction,direction)>0.001225 ? mix(baseRay,normalize(direction),0.48) : baseRay;
          vec2 rayUv=normalize(blended)/u_worldPerUv;
          float invSteps=1.0/(u_postTraceSteps+1.0);
          vec3 color=vec3(0.0); float sum=0.0;
          for(int i=1;i<=8;i++) {
            float n=float(i);
            if(n>u_postTraceSteps) break;
            vec2 sampleUv=uv+rayUv*(3.5*n+0.65*n*n);
            if(sampleUv.x<0.0 || sampleUv.y<0.0 || sampleUv.x>u_sceneExtent.x || sampleUv.y>u_sceneExtent.y) break;
            vec3 target=materialAt(sampleUv);
            float hit=max(target.b,target.r);
            float weight=smoothstep(0.2,0.8,hit)*(1.0-n*invSteps);
            if(weight>0.0) {
              color+=sampleWorldFast(sampleUv,halfTexel,maxUv)*weight;
              sum+=weight;
              if(sum>=1.45) break;
            }
          }
          confidence=clamp(sum*0.92,0.0,1.0);
          return sum>0.0001 ? color/sum : vec3(0.0);
        }

        vec3 lightSurface(
          vec2 uv,vec2 worldPos,vec3 center,vec3 normal,float water,float wetGround,float unit,
          bool reflective,vec2 halfTexel,vec2 maxUv
        ) {
          vec3 result=center;
          if(u_surfaceHighlights>0.5) {
            vec3 halfSun=vec3(-0.261953,-0.261953,0.928849);
            float centerLuma=luminance(center);
            float brightSurface=smoothstep(0.06,0.55,centerLuma);
            float chroma=max(center.r,max(center.g,center.b))-min(center.r,min(center.g,center.b));
            float mineralSheen=(1.0-smoothstep(0.05,0.22,chroma))*smoothstep(0.24,0.72,centerLuma);
            float dryGroundGloss=mineralSheen*(1.0-water)*(1.0-unit)*0.11;
            float gloss=(wetGround*0.54+dryGroundGloss)*brightSurface;
            float ndh=max(dot(normal,halfSun),0.0);
            float s2=ndh*ndh; float s4=s2*s2; float s8=s4*s4;
            float spec=s8*s4*s2*ndh;
            vec3 specColor=u_atmosphereMood>0.5 && u_atmosphereMood<1.5
              ? vec3(1.0,0.86,0.62)
              : (u_atmosphereMood>2.5 ? vec3(0.68,0.80,0.98) : vec3(0.98,0.94,0.84));
            result+=specColor*spec*gloss*0.44*u_sunStrength;
          }
          if(reflective && water < 0.05) {
            float hit;
            vec3 reflection=sceneReflection(uv,worldPos,reflect(vec3(0.0,0.0,-1.0),normal).xy,water,halfTexel,maxUv,hit);
            float reflectivity=wetGround*0.24;
            result=mix(result,reflection,clamp(reflectivity*hit,0.0,0.28));
          }
          return result;
        }

        vec3 chromaticBloomColor(vec2 uv,vec3 c,float l) {
          float maxCh=max(c.r,max(c.g,c.b));
          // Exact zero-diff early-out: if maxCh <= 0.76 then both chromaEnergy and hotEnergy (l <= maxCh < 0.88) are 0!
          if(maxCh<=0.76) return vec3(0.0);
          float minCh=min(c.r,min(c.g,c.b));
          float sat=(maxCh-minCh)/max(maxCh,0.001);
          // Vivid saturated emissives (fire orange, crimson lasers/beacons, cobalt reactor cores,
          // cyan lightning, amber launch pads) bloom by peak channel * saturation so deep reds and
          // electric blues produce true rich colored halos ("光晕色彩") even below white luma.
          // Guard matte painted team-green hulls (high G, very low R & B) below 0.84 so normal
          // painted green armor stays razor-sharp while glowing energy orbs still halo cleanly.
          float flatGreenPenalty=(c.g>=maxCh-0.01 && max(c.r,c.b)<0.22) ? smoothstep(0.80,0.94,c.g) : 1.0;
          float chromaEnergy=max(maxCh-0.76,0.0)*smoothstep(0.42,0.80,sat)*1.85*flatGreenPenalty;
          float hotEnergy=max(l-0.88,0.0)*0.45;
          float energy=max(chromaEnergy,hotEnergy);
          if(energy<=0.0001) return vec3(0.0);
          vec3 normC=c/max(maxCh,0.001);
          vec3 vividHue=mix(normC,normC*normC,0.48);
          float vhMax=max(vividHue.r,max(vividHue.g,vividHue.b));
          vividHue/=max(vhMax,0.001);
          return vividHue*energy;
        }

        vec3 chromaticBloomTap(vec2 uv,vec2 halfTexel,vec2 maxUv) {
          vec3 c=sampleWorldFast(uv,halfTexel,maxUv);
          if(max(c.r,max(c.g,c.b))<=0.76) return vec3(0.0);
          return chromaticBloomColor(uv,c,luminance(c));
        }

        vec3 evalDynamicLight(
          vec2 uv,vec2 worldPos,vec3 normal,float water,float wetGround,float unit,
          vec4 lightPos,vec4 lightCol,float moodBoost
        ) {
          float radius=lightPos.z;
          if(lightPos.w<=0.001 || radius<=1.0) return vec3(0.0);
          vec2 delta=(uv-lightPos.xy)*u_worldPerUv;
          float distSq=dot(delta,delta);
          if(distSq>=radius*radius) return vec3(0.0);
          float dist=sqrt(distSq);
          float ratio=dist/radius;
          float t=1.0-ratio;
          float atten=t*t/(1.0+ratio*ratio*1.85);
          // Smooth bounce-illumination pool across terrain, water and unit steel without a blinding
          // central hotspot over projectiles or explosions.
          float strength=atten*lightPos.w*moodBoost;
          vec3 ldir=normalize(vec3(-delta,max(18.0,radius*0.35)));
          float ndl=0.72+0.42*max(dot(normal,ldir),0.0);
          // Rippling colored shimmer across water and wet ground under explosions/beams.
          float waveSparkle=1.0;
          float nh=max(dot(normal,normalize(ldir+vec3(0.0,0.0,1.0))),0.0);
          float nh2=nh*nh; float nh4=nh2*nh2;
          float spec=nh4*nh4*nh2;
          if(water>0.1 || wetGround>0.05) {
            float ripple=0.5+0.5*sin(dot(worldPos,vec2(0.16,0.11))+u_time*2.6);
            waveSparkle=1.0+(water*0.56+wetGround*0.34)*(0.35+0.65*ripple+spec*0.65);
          }
          // Subtle metallic bounce + crisp specular glint on HD steel units without washing out projectiles.
          float unitGain=0.26+spec*0.18;
          float surfaceGain=mix(ndl*waveSparkle*0.46,unitGain,unit);
          return lightCol.rgb*(strength*surfaceGain);
        }

        vec3 accumulateDynamicLights(vec2 uv,vec2 worldPos,vec3 normal,float water,float wetGround,float unit) {
          float moodBoost=u_atmosphereMood>2.5 ? 1.55 : (u_atmosphereMood>0.5 && u_atmosphereMood<1.5 ? 1.15 : 0.82);
          vec3 total=vec3(0.0);
          if(u_dynLightCount>0.5) total+=evalDynamicLight(uv,worldPos,normal,water,wetGround,unit,u_dynLightPos0,u_dynLightCol0,moodBoost);
          if(u_dynLightCount>1.5) total+=evalDynamicLight(uv,worldPos,normal,water,wetGround,unit,u_dynLightPos1,u_dynLightCol1,moodBoost);
          if(u_dynLightCount>2.5) total+=evalDynamicLight(uv,worldPos,normal,water,wetGround,unit,u_dynLightPos2,u_dynLightCol2,moodBoost);
          if(u_dynLightCount>3.5) total+=evalDynamicLight(uv,worldPos,normal,water,wetGround,unit,u_dynLightPos3,u_dynLightCol3,moodBoost);
          if(u_dynLightCount>4.5) total+=evalDynamicLight(uv,worldPos,normal,water,wetGround,unit,u_dynLightPos4,u_dynLightCol4,moodBoost);
          if(u_dynLightCount>5.5) total+=evalDynamicLight(uv,worldPos,normal,water,wetGround,unit,u_dynLightPos5,u_dynLightCol5,moodBoost);
          return total;
        }

        float rainRippleLayer(vec2 worldPos,float scale,float speed,float seed) {
          vec2 g=worldPos*scale;
          vec2 id=floor(g);
          vec2 f=fract(g)-0.5;
          float h=postHash(id+vec2(seed,seed*1.7));
          float phase=fract(u_time*speed+h);
          vec2 center=(vec2(postHash(id+vec2(17.1,3.7)),postHash(id+vec2(9.3,23.5)))-0.5)*0.48;
          float d=length(f-center);
          float ring=smoothstep(0.06,0.0,abs(d-phase*0.42))*(1.0-phase)*(1.0-phase);
          return ring*step(0.32,h);
        }

        float rainStreakLayer(vec2 pos,float scaleX,float scaleY,float speed,float seed) {
          vec2 slanted=vec2(pos.x+pos.y*0.24,pos.y);
          vec2 p=vec2(slanted.x*scaleX,slanted.y*scaleY-u_time*speed);
          vec2 id=floor(p);
          vec2 f=fract(p);
          float h=postHash(id+vec2(seed,seed*2.3));
          float xDist=abs(f.x-(0.25+0.5*h));
          float core=smoothstep(0.065,0.0,xDist);
          float tail=smoothstep(0.0,0.28,f.y)*smoothstep(0.95,0.22,f.y);
          return core*tail*step(0.68,h);
        }

        float snowFlakeLayer(vec2 pos,float scale,float speed,float seed) {
          vec2 p=pos*scale;
          p.y-=u_time*speed;
          p.x+=sin(u_time*0.85+floor(p.y)*0.7+seed)*0.32;
          vec2 id=floor(p);
          vec2 f=fract(p)-0.5;
          float h=postHash(id+vec2(seed,seed*1.9));
          vec2 off=(vec2(postHash(id+vec2(4.1,11.3)),postHash(id+vec2(19.7,5.2)))-0.5)*0.55;
          float d=length(f-off);
          return smoothstep(0.14,0.03,d)*step(0.76,h);
        }

        vec3 applyWeather(vec3 color,vec2 screenNorm,vec2 worldPos,float water,float wetGround) {
          if(u_weatherMode<0.5) return color;
          if(u_weatherMode<1.5) {
            // 1: Drifting world-anchored cloud shadows gliding across the battlefield.
            vec2 cp=worldPos*0.0022+vec2(u_time*0.022,u_time*0.011);
            float c1=postNoise(cp);
            float c2=postNoise(cp*2.15+vec2(7.3,-4.1));
            float cloud=smoothstep(0.46,0.82,c1*0.68+c2*0.32);
            return mix(color,color*vec3(0.76,0.81,0.90),cloud*0.42);
          }
          if(u_weatherMode<2.5) {
            // 2: Rain storm with animated concentric raindrop ripples on water/puddles + slanted rain streaks.
            vec3 outColor=mix(color,color*vec3(0.86,0.91,0.97),0.22);
            float wetMask=clamp(water+wetGround*0.75,0.0,1.0);
            if(wetMask>0.04) {
              float rip=rainRippleLayer(worldPos,0.042,0.92,1.3)+rainRippleLayer(worldPos,0.068,1.18,5.7)*0.72;
              outColor+=vec3(0.62,0.74,0.84)*rip*wetMask*0.26;
            }
            float streaks=rainStreakLayer(worldPos,0.055,0.013,2.4,2.1)*0.16
                        + rainStreakLayer(worldPos,0.095,0.021,3.3,8.4)*0.11;
            outColor+=vec3(0.70,0.80,0.90)*streaks;
            return outColor;
          }
          if(u_weatherMode<3.5) {
            // 3: Soft multi-depth wind-blown snowfall + gentle crisp frost haze.
            vec3 outColor=mix(color,vec3(0.78,0.84,0.92),0.05);
            float flakes=snowFlakeLayer(worldPos,0.032,0.65,3.1)*0.48
                       + snowFlakeLayer(worldPos,0.058,0.45,11.7)*0.30;
            return outColor+vec3(0.92,0.96,1.0)*flakes*(vec3(1.0)-outColor*0.5);
          }
          // 4: Drifting battlefield embers and subtle warm combat haze.
          vec2 ep=worldPos*0.036+vec2(-u_time*0.22,u_time*0.58);
          ep.x+=sin(ep.y*0.6+u_time*1.3)*0.35;
          vec2 id=floor(ep);
          vec2 f=fract(ep)-0.5;
          float h=postHash(id+vec2(13.7,4.9));
          vec2 off=(vec2(postHash(id+vec2(2.3,8.1)),postHash(id+vec2(14.5,6.7)))-0.5)*0.62;
          float d=length(f-off);
          float ember=smoothstep(0.11,0.015,d)*step(0.84,h)*(0.55+0.45*sin(u_time*4.5+h*25.0));
          vec3 emberColor=mix(vec3(1.0,0.38,0.06),vec3(1.0,0.78,0.24),fract(h*13.0));
          float edgeHaze=smoothstep(0.32,0.98,length(screenNorm-0.5));
          vec3 outColor=mix(color,color*vec3(1.04,0.95,0.88),edgeHaze*0.18);
          return outColor+emberColor*ember*0.85;
        }

        vec3 applySelectiveVibrance(vec3 color,float amount) {
          float l=luminance(color);
          float maxCh=max(color.r,max(color.g,color.b));
          float minCh=min(color.r,min(color.g,color.b));
          float sat=(maxCh-minCh)/max(maxCh,0.001);
          float gain=1.0+amount*(1.0-sat*0.45);
          return clamp(mix(vec3(l),color,gain),vec3(0.0),vec3(1.0));
        }

        vec3 applyAtmosphereMood(vec3 color,vec2 screenNorm,float spriteCoverage,float sunlight) {
          float vig=1.0-smoothstep(0.52,1.14,length(screenNorm-0.5))*0.06;
          if(u_atmosphereMood<0.5) {
            // 0: Natural sunlit daylight — vibrant, crisp, sunlit colors focused on terrain tiles
            // & environment (grass, foliage, sand, turquoise/marine water), tapering smoothly to 0
            // on high-luma projectiles/VFX so shots remain razor-sharp and readable while unit base
            // pigments stay exact.
            float l=luminance(color);
            float sunFactor=clamp(sunlight,0.0,1.5);
            float envMask=1.0-smoothstep(0.58,0.84,l);
            vec3 split=mix(vec3(0.98,1.01,1.045),vec3(1.06,1.035,0.96),smoothstep(0.16,0.72,l));
            vec3 envBase=color*mix(vec3(1.0),split,envMask);
            vec3 worldGraded=applySelectiveVibrance(envBase,0.24*sunFactor*envMask)*vig;
            return mix(worldGraded,color,spriteCoverage);
          }
          float l=luminance(color);
          if(u_atmosphereMood<1.5) {
            // 1: Golden Hour / Dusk — rich warm amber sunlight, cool violet-indigo shadows.
            vec3 graded=applySelectiveVibrance(color*mix(vec3(0.76,0.78,0.94),vec3(1.15,0.97,0.76),smoothstep(0.14,0.78,l)),0.10);
            float sunWash=clamp(1.0-length(screenNorm-vec2(0.08,0.08))*0.95,0.0,1.0);
            graded+=vec3(0.11,0.06,0.015)*sunWash*(vec3(1.0)-graded);
            graded*=mix(1.0,vig,0.85);
            return mix(graded,mix(color,graded,0.62),spriteCoverage);
          }
          if(u_atmosphereMood<2.5) {
            // 2: Overcast / Tactical Storm — cool cinematic slate palette.
            vec3 desat=mix(vec3(l),color,0.84);
            vec3 graded=desat*vec3(0.89,0.94,1.01)*mix(1.0,vig,0.9);
            return mix(graded,mix(color,graded,0.55),spriteCoverage);
          }
          // 3: Night Ops — deep moonlit silver-blue battlefield where explosions & colored halos pop!
          vec3 moon=mix(vec3(l),color,0.78)*vec3(0.45,0.56,0.78);
          moon=max(moon,vec3(0.025,0.035,0.060)*smoothstep(0.02,0.18,l));
          float nightVig=1.0-smoothstep(0.38,1.05,length(screenNorm-0.5))*0.20;
          vec3 graded=moon*nightVig;
          return mix(graded,mix(color*vec3(0.66,0.74,0.90),graded,0.45),spriteCoverage);
        }

        vec4 rwppLightWorld(vec2 sceneUv) {
          vec2 uv = clamp(sceneUv, vec2(0.0), vec2(1.0));
          vec2 texel = 1.0 / vec2(textureSize(u_texture, 0));
          vec2 halfTexel = texel * 0.5;
          bool materialPass = u_materialPass > 0.5;
          vec2 extent = materialPass ? u_sceneExtent : vec2(1.0);
          vec2 maxUv = max(halfTexel, extent - halfTexel);
          vec3 center = sampleWorldFast(uv, halfTexel, maxUv);
          vec3 sourceCenter = center;
          vec3 tag = materialPass ? materialAt(uv) : vec3(0.0);
          float spriteCoverage = clamp(tag.b, 0.0, 1.0);
          vec2 screenNorm = uv / max(u_sceneExtent, vec2(0.0001));
          vec2 worldPos = u_cameraWorldOrigin + uv * u_worldPerUv;
          float rainWet = (u_weatherMode > 1.5 && u_weatherMode < 2.5) ? 0.38 * u_wetStrength : 0.0;

          vec2 uvN = uv + vec2(0.0, -2.0 * texel.y);
          vec2 uvS = uv + vec2(0.0,  2.0 * texel.y);
          vec2 uvE = uv + vec2( 2.0 * texel.x, 0.0);
          vec2 uvW = uv + vec2(-2.0 * texel.x, 0.0);
          vec3 north = sampleWorldFast(uvN, halfTexel, maxUv);
          vec3 south = sampleWorldFast(uvS, halfTexel, maxUv);
          vec3 east  = sampleWorldFast(uvE, halfTexel, maxUv);
          vec3 west  = sampleWorldFast(uvW, halfTexel, maxUv);

          // Tight 1-texel taps for Contrast-Adaptive Sharpening (CAS) — preserves fine zoomed-out
          // unit outlines, turrets, team stripes, and terrain detail cleanly without ringing.
          vec3 cN1 = sampleWorldFast(uv + vec2(0.0, -texel.y), halfTexel, maxUv);
          vec3 cS1 = sampleWorldFast(uv + vec2(0.0,  texel.y), halfTexel, maxUv);
          vec3 cE1 = sampleWorldFast(uv + vec2( texel.x, 0.0), halfTexel, maxUv);
          vec3 cW1 = sampleWorldFast(uv + vec2(-texel.x, 0.0), halfTexel, maxUv);

          vec4 neighborLuma = vec4(luminance(north), luminance(south), luminance(east), luminance(west));

          float water = 0.0;
          float wetGround = 0.0;
          vec3 surfaceNormal = vec3(0.0, 0.0, 1.0);
          if(materialPass) {
            float landMask = 1.0 - spriteCoverage;
            water = clamp(tag.r, 0.0, 1.0) * landMask;
            float dryLand = (1.0 - water) * landMask;
            float coast = (tag.g - 0.5) * 12.0;
            float coastalWet = (1.0 - smoothstep(0.0, 3.4, max(-coast, 0.0))) * dryLand * u_wetStrength;
            wetGround = max(coastalWet, rainWet * dryLand);
            bool reflective = u_postSSR > 0.5 && wetGround > 0.02 && water < 0.05;
            bool needSurface = spriteCoverage < 0.999 && (u_surfaceHighlights > 0.5 || reflective);
            if(needSurface || u_dynLightCount > 0.5) {
              vec2 grad = vec2(neighborLuma.w - neighborLuma.z, neighborLuma.x - neighborLuma.y);
              surfaceNormal = normalize(vec3(grad * 1.25, 1.0));
            }
            if(needSurface) {
              center = lightSurface(uv, worldPos, center, surfaceNormal, water, wetGround, spriteCoverage, reflective, halfTexel, maxUv);
            }
          }
          float centerLuma = luminance(center);
          float neighborhoodLuma = (neighborLuma.x+neighborLuma.y+neighborLuma.z+neighborLuma.w)*0.25;

          // A gentle S-curve strengthens midtones while keeping black and white anchored;
          // lighter on materialPass so grass/soil/water tiles stay fresh and luminous instead of crushed dark.
          float sStrength = materialPass ? 0.22 : 0.40;
          float contrastLuma = centerLuma +
              sStrength * centerLuma * (1.0 - centerLuma) * (2.0 * centerLuma - 1.0);

          // Sharpen only local luminance edges; clamp the high-pass term to limit ringing.
          float edge = centerLuma - neighborhoodLuma;
          float edgeWeight = smoothstep(0.012, 0.10, abs(edge));
          float sharpenedLuma = contrastLuma + clamp(edge, -0.06, 0.06) * 0.15 * edgeWeight;

          float sunlight = clamp(u_sunStrength,0.0,3.0);
          vec3 bloomColor=vec3(0.0);
          if(!materialPass) {
            // Fallback bloom limits highlights to the immediate neighborhood.
            vec4 bright=max(neighborLuma-0.78,vec4(0.0));
            float brightTaps=max(centerLuma-0.78,0.0)+bright.x+bright.y+bright.z+bright.w;
            float wideBright=max(luminance(sampleWorldFast(uv+vec2(6.0*texel.x,0.0),halfTexel,maxUv))-0.70,0.0)
                + max(luminance(sampleWorldFast(uv-vec2(6.0*texel.x,0.0),halfTexel,maxUv))-0.70,0.0)
                + max(luminance(sampleWorldFast(uv+vec2(0.0,6.0*texel.y),halfTexel,maxUv))-0.70,0.0)
                + max(luminance(sampleWorldFast(uv-vec2(0.0,6.0*texel.y),halfTexel,maxUv))-0.70,0.0);
            float bScalar=min((brightTaps*0.07+wideBright*0.035)*(0.6+0.4*sunlight),0.06);
            bloomColor=vec3(bScalar);
          } else if(u_dynamicBloom>0.5) {
            // Smooth staggered 3-ring isotropic colored optical halo ("光晕色彩"):
            // Ring 1 (2px cardinal, reused for 0 extra fetches) + Ring 2 (5.4px 4-tap rotated +22 deg)
            // + Ring 3 (10.1px 4-tap rotated -22 deg): 8 extra fetches instead of 16 (50% less bloom bandwidth).
            vec2 r2A=texel*vec2(5.0,2.0);
            vec2 r2B=texel*vec2(-2.0,5.0);
            vec2 r3A=texel*vec2(9.4,-3.8);
            vec2 r3B=texel*vec2(3.8,9.4);
            vec3 innerBloom=chromaticBloomColor(uvN,north,neighborLuma.x)
                + chromaticBloomColor(uvS,south,neighborLuma.y)
                + chromaticBloomColor(uvE,east,neighborLuma.z)
                + chromaticBloomColor(uvW,west,neighborLuma.w);
            vec3 midBloom=chromaticBloomTap(uv+r2A,halfTexel,maxUv)
                + chromaticBloomTap(uv-r2A,halfTexel,maxUv)
                + chromaticBloomTap(uv+r2B,halfTexel,maxUv)
                + chromaticBloomTap(uv-r2B,halfTexel,maxUv);
            vec3 wideBloom=chromaticBloomTap(uv+r3A,halfTexel,maxUv)
                + chromaticBloomTap(uv-r3A,halfTexel,maxUv)
                + chromaticBloomTap(uv+r3B,halfTexel,maxUv)
                + chromaticBloomTap(uv-r3B,halfTexel,maxUv);
            vec3 halo=innerBloom*0.024 + midBloom*0.098 + wideBloom*0.060;
            float bloomScale=u_atmosphereMood>2.5 ? max(sunlight,0.85)*1.40 : max(sunlight,0.45);
            vec3 rawBloom=min(halo*bloomScale,vec3(0.20));
            // Keep near-black smoke pixels (centerLuma < 0.03) neutral & dark next to bright fire,
            // while full-luma terrain & units receive the soft colored halo!
            float smokeSafe=smoothstep(0.03,0.16,centerLuma);
            vec3 neutralCap=min(vec3(luminance(rawBloom)),vec3(0.09));
            bloomColor=mix(neutralCap,rawBloom,smokeSafe);
            // On opaque matte sprites/factories, allow ONLY strong saturated emissive halos
            // (fireballs, lasers, plasma cores, beacons) to softly spill colored glow onto unit armor,
            // preventing neutral sunlight/terrain bloom from washing out non-emissive steel roofs.
            if(spriteCoverage>0.001) {
              float bMax=max(bloomColor.r,max(bloomColor.g,bloomColor.b));
              float bMin=min(bloomColor.r,min(bloomColor.g,bloomColor.b));
              float bSat=(bMax-bMin)/max(bMax,0.001);
              float emissiveSpill=smoothstep(0.55,0.82,bSat)*smoothstep(0.05,0.14,bMax)*0.45;
              bloomColor=mix(bloomColor,bloomColor*emissiveSpill,spriteCoverage);
            }
          }
          // Compress exposure near white instead of clipping snow/stone texture.
          float exposed = clamp(sharpenedLuma,0.0,1.0);
          float exposure = 1.0+(sunlight-0.45)*0.30;
          float baseLuma = exposed*exposure/(1.0+exposed*(exposure-1.0));

          // Scale RGB together by exposure/contrast only; add bloom separately so near-black
          // smoke/shadows next to bright fire never amplify 1-LSB color noise into neon hues.
          float sourceMax = max(center.r, max(center.g, center.b));
          float scale = baseLuma / max(centerLuma, 0.0001);
          scale = min(scale, 1.0 / max(sourceMax, 0.0001));
          vec3 detailed = centerLuma > 0.0001 ? center * scale : vec3(baseLuma);
          detailed = mix(detailed, sourceCenter, spriteCoverage);

          // Zoom-adaptive 1-texel Contrast-Adaptive Sharpening (CAS) applied cleanly to BOTH units
          // and terrain so zoomed-out tactical views stay razor-sharp with strong silhouette pop.
          float zoomOutT = materialPass ? smoothstep(900.0, 2200.0, max(u_worldPerUv.x, u_worldPerUv.y)) : 0.25;
          vec3 casMin = min(sourceCenter, min(min(cN1, cS1), min(cE1, cW1)));
          vec3 casMax = max(sourceCenter, max(max(cN1, cS1), max(cE1, cW1)));
          vec3 casAmp = sqrt(clamp(min(casMin, vec3(1.0) - casMax) / max(casMax, vec3(0.0001)), vec3(0.0), vec3(1.0)));
          float casPeak = mix(mix(0.18, 0.34, zoomOutT), mix(0.24, 0.52, zoomOutT), spriteCoverage);
          vec3 casW = -casAmp * (casPeak * 0.20);
          vec3 casSharpened = (sourceCenter + (cN1 + cS1 + cE1 + cW1) * casW) / max(vec3(1.0) + 4.0 * casW, vec3(0.25));
          vec3 casDelta = clamp(casSharpened - sourceCenter, vec3(-0.14), vec3(0.14));
          detailed = clamp(detailed + casDelta, vec3(0.0), vec3(1.0));

          if(materialPass) {
            detailed += bloomColor * (vec3(1.0) - detailed * 0.86);
          } else {
            detailed += bloomColor * (vec3(1.0) - detailed);
          }

          if(materialPass) {
            detailed=applyAtmosphereMood(detailed,screenNorm,spriteCoverage,sunlight);
            if(u_dynLightCount>0.5) {
              vec3 dyn=accumulateDynamicLights(uv,worldPos,surfaceNormal,water,wetGround,spriteCoverage);
              detailed+=dyn*(vec3(1.0)-detailed*0.82);
            }
            if(u_weatherMode>0.5) {
              detailed=applyWeather(detailed,screenNorm,worldPos,water,wetGround);
            }
          }
          return vec4(clamp(detailed, vec3(0.0), vec3(1.0)), 1.0);
        }
        void main() {
          gl_FragColor = rwppLightWorld(v_texCoords) * v_color;
        }
    """.trimIndent()

    /** Native post_displacement coordinates and neutral value, followed by the same world lighting.
     * screenBase is the raw world FBO, not the already lit screen: apply lighting exactly once.
     * Material lookups use the displaced UV too, so water/sprite coverage follows the wave.
     */
    val DISPLACEMENT_FRAGMENT_SHADER: String = FRAGMENT_SHADER
        .substringBefore("void main() {")
        .replace(Regex("\\bu_texture\\b"), "screenBase") + """
        uniform sampler2D u_texture;
        uniform vec2 screenBaseSize;
        uniform vec2 u_resolution;
        uniform float u_offsetBy;
        uniform float u_uiScaling;
        void main() {
          vec2 usedScreenSize=u_resolution/max(screenBaseSize,vec2(1.0));
          vec2 screenUV=gl_FragCoord.xy/max(u_resolution*u_uiScaling,vec2(1.0));
          screenUV.y=1.0-screenUV.y;
          screenUV*=usedScreenSize;
          vec4 spriteColor=texture2D(u_texture,v_texCoords);
          vec2 screenOffset=u_offsetBy*(spriteColor.xy-vec2(128.0/255.0))*spriteColor.a*v_color.a;
          // Blue channel below 1.0 encodes a seamless scalar heat-air mask around flamethrower streams
          // (vanilla shockwaves keep B=1.0). Evaluates smooth world-locked rising convective mirage waves.
          float heatMask=clamp(1.0-spriteColor.b,0.0,1.0)*v_color.a;
          vec2 heatUvOffset=vec2(0.0);
          if(heatMask>0.004) {
            vec2 worldScale=u_materialPass>0.5
              ? max(u_worldPerUv,vec2(1.0))
              : max(u_resolution/max(usedScreenSize,vec2(0.001)),vec2(1.0));
            vec2 wPos=(u_materialPass>0.5 ? u_cameraWorldOrigin : vec2(0.0))+screenUV*worldScale;
            float tH=u_time;
            float n1=postNoise(vec2(wPos.x*0.085,wPos.y*0.060+tH*4.8));
            float n2=postNoise(vec2(wPos.x*0.165-tH*1.1,wPos.y*0.125+tH*8.2));
            float wX=sin(wPos.y*0.28+tH*15.0+n1*4.5)*0.62+(n2-0.5)*0.95;
            float wY=cos(wPos.x*0.22+wPos.y*0.10+tH*11.5+n1*3.8)*0.36+(n1-0.5)*0.55;
            float hPow=heatMask*(0.45+0.55*heatMask);
            heatUvOffset=vec2(wX*3.8,wY*2.2)*hPow/worldScale;
          }
          vec2 offsetScreenUV=clamp(screenUV+screenOffset+heatUvOffset,vec2(0.0),usedScreenSize);
          vec4 lit=rwppLightWorld(offsetScreenUV);
          if(u_materialPass>0.5) {
            float dispMagSq=dot(screenOffset,screenOffset);
            if(dispMagSq>0.00000144) {
              float dispMag=sqrt(dispMagSq);
              // Single-pass prism dispersion scaled by local lighting gain (avoids 2 extra full post evaluations).
              vec2 dispHalfTexel=0.5/vec2(textureSize(screenBase,0));
              vec2 dispMaxUv=max(dispHalfTexel,u_sceneExtent-dispHalfTexel);
              vec2 prism=screenOffset*0.16;
              vec2 uvR=clamp(offsetScreenUV+prism,vec2(0.0),usedScreenSize);
              vec2 uvB=clamp(offsetScreenUV-prism,vec2(0.0),usedScreenSize);
              vec3 rawC=sampleWorldFast(offsetScreenUV,dispHalfTexel,dispMaxUv);
              float rawR=sampleWorldFast(uvR,dispHalfTexel,dispMaxUv).r;
              float rawB=sampleWorldFast(uvB,dispHalfTexel,dispMaxUv).b;
              float rSample=clamp(rawR*clamp(lit.r/max(rawC.r,0.04),0.25,2.2),0.0,1.0);
              float bSample=clamp(rawB*clamp(lit.b/max(rawC.b,0.04),0.25,2.2),0.0,1.0);
              float prismWeight=smoothstep(0.0012,0.012,dispMag)*0.55;
              lit.r=mix(lit.r,rSample,prismWeight);
              lit.b=mix(lit.b,bSample,prismWeight);
              float rim=smoothstep(0.0025,0.018,dispMag)*0.11;
              lit.rgb=clamp(lit.rgb+vec3(0.95,0.88,0.78)*rim*(vec3(1.0)-lit.rgb),vec3(0.0),vec3(1.0));
            }
          }
          gl_FragColor=lit;
        }
    """.trimIndent()

    /**
     * Desktop OpenGL overlay variant of [DISPLACEMENT_FRAGMENT_SHADER].
     * On desktop, `RWGameEngine.drawAll` renders `postBaseImage.draw()` (already running full
     * `rwppLightWorld`) immediately BEFORE `postDisplacementImage.draw()`. Discarding neutral
     * pixels (`screenOffset == 0 && heatMask <= 0.004`) when `u_overlayPass > 0.5` skips the
     * redundant 2nd full-screen lighting pass on ~95-99% of the screen during flamethrowers & blasts!
     * Kept separate from [DISPLACEMENT_FRAGMENT_SHADER] so Android SkSL (which forbids `discard`)
     * stays 100% compatible and shares the exact same displacement equations.
     */
    val DESKTOP_DISPLACEMENT_FRAGMENT_SHADER: String = DISPLACEMENT_FRAGMENT_SHADER
        .replace(
            "uniform float u_uiScaling;",
            "uniform float u_uiScaling;\n        uniform float u_overlayPass;"
        )
        .replace(
            "float heatMask=clamp(1.0-spriteColor.b,0.0,1.0)*v_color.a;",
            "float heatMask=clamp(1.0-spriteColor.b,0.0,1.0)*v_color.a;\n" +
                "          if(u_overlayPass>0.5 && dot(screenOffset,screenOffset)<=0.00000001 && heatMask<=0.004) discard;"
        )
}
