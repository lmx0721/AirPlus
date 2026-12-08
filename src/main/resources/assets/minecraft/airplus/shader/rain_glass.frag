#version 120

uniform sampler2D Sampler0;
uniform sampler2D Sampler2;
uniform vec2 uResolution;

uniform float StaticTime;
uniform float FlowTime;
uniform float Amount;
uniform float Density;
uniform float Refraction;
uniform float TrailClear;
uniform float StaticDrops;
uniform float DropletScale;
uniform float FlowStrength;
uniform float MistStrength;

float hash11(float p) {
    p = fract(p * 0.1031);
    p *= p + 33.33;
    p *= p + p;
    return fract(p);
}

float hash21(vec2 p) {
    vec3 p3 = fract(vec3(p.xyx) * 0.1031);
    p3 += dot(p3, p3.yzx + 33.33);
    return fract((p3.x + p3.y) * p3.z);
}

vec3 hash23(vec2 p) {
    vec3 p3 = fract(vec3(p.xyx) * vec3(0.1031, 0.1030, 0.0973));
    p3 += dot(p3, p3.yxz + 33.33);
    return fract((p3.xxy + p3.yzz) * p3.zyx);
}

float vnoise(vec2 p) {
    vec2 i = floor(p);
    vec2 f = fract(p);
    f = f * f * (3.0 - 2.0 * f);
    float a = hash21(i);
    float b = hash21(i + vec2(1.0, 0.0));
    float c = hash21(i + vec2(0.0, 1.0));
    float d = hash21(i + vec2(1.0, 1.0));
    return mix(mix(a, b, f.x), mix(c, d, f.x), f.y);
}

float fbm(vec2 p) {
    float v = 0.0;
    float a = 0.5;
    mat2 rot = mat2(0.80, 0.60, -0.60, 0.80);
    for (int i = 0; i < 4; i++) {
        v += a * vnoise(p);
        p = rot * p * 2.03 + vec2(17.1, 31.7);
        a *= 0.5;
    }
    return v;
}

float stickSlip(float u) {
    return clamp(u - 0.062 * sin(u * 6.2831853) - 0.022 * sin(u * 12.5663706), 0.0, 1.0);
}

vec2 clampUv(vec2 uv) {
    return clamp(uv, vec2(0.0015), vec2(0.9985));
}

vec3 slidingDropLayer(vec2 uv, float t, vec2 grid, float densityGate, float seedOffset) {
    vec2 origUv = uv;
    uv.y += t * 0.24;

    vec2 scaled = uv * grid;
    vec2 id = floor(scaled);
    float colOffset = hash11(id.x * 19.37 + seedOffset);
    scaled.y += colOffset * 1.75;
    id = floor(scaled);

    vec3 rnd = hash23(id + vec2(seedOffset, seedOffset * 0.71));
    float active = smoothstep(densityGate, min(densityGate + 0.14, 0.999), rnd.y);
    if (active <= 0.001) {
        return vec3(0.0);
    }

    vec2 st = fract(scaled) - 0.5;
    float aspect = grid.x / grid.y;

    float cycle = fract(t * 0.34 + rnd.z);
    float life = smoothstep(0.0, 0.09, cycle) * (1.0 - smoothstep(0.88, 1.0, cycle));
    if (life <= 0.001) {
        return vec3(0.0);
    }

    float dropY = mix(0.41, -0.41, stickSlip(cycle));

    float yPhase = origUv.y * 15.0 + rnd.z * 6.28318;
    float wiggle = (sin(yPhase) * 0.58 + sin(yPhase * 2.35 + rnd.x * 5.0) * 0.26) * 0.14;
    float dropX = (rnd.x - 0.5) * 0.44 + wiggle;

    vec2 d = (st - vec2(dropX, dropY)) * vec2(1.0, aspect * 0.72);
    float pinch = clamp(1.0 - max(0.0, d.y) * 0.58, 0.54, 1.12);
    d.x /= pinch;

    float radius = (0.145 + 0.085 * fract(rnd.x * 13.7));
    float dist = length(d);
    float rNorm = clamp(dist / radius, 0.0, 1.0);
    float dome = sqrt(max(0.0, 1.0 - rNorm * rNorm)) * (1.0 - smoothstep(0.86, 1.0, rNorm));

    float above = smoothstep(-0.008, 0.014, st.y - dropY);
    float trailSpan = 1.0 - smoothstep(dropY, 0.47, st.y);
    float trailHalfW = radius * (0.52 + 0.42 * trailSpan);
    float trailDx = abs(st.x - dropX);
    float wiped = (1.0 - smoothstep(trailHalfW * 0.35, trailHalfW * 1.15, trailDx)) * above * pow(trailSpan, 0.75);

    float beadCellY = origUv.y * grid.y * 5.2 + rnd.x * 7.0;
    float beadId = floor(beadCellY);
    float beadRnd = hash11(beadId * 31.7 + id.x * 11.3 + seedOffset);
    float beadLocalY = fract(beadCellY) - 0.5;
    float beadXOff = (beadRnd - 0.5) * trailHalfW * 0.55;
    vec2 bd = vec2((st.x - dropX - beadXOff), beadLocalY * (aspect / 5.2) * 0.85);
    float beadR = radius * (0.28 + 0.22 * beadRnd);
    float bNorm = clamp(length(bd) / beadR, 0.0, 1.0);
    float trailBead = sqrt(max(0.0, 1.0 - bNorm * bNorm))
                    * (1.0 - smoothstep(0.78, 1.0, bNorm))
                    * step(0.46, beadRnd)
                    * above * pow(trailSpan, 0.65);

    float w = active * life;
    return vec3(dome * w, clamp(max(wiped, dome * 0.95) * w, 0.0, 1.0), trailBead * w * 0.72);
}

float staticMicroBeads(vec2 uv, float t, float freq, float densityGate, float seed) {
    vec2 p = uv * freq;
    vec2 id = floor(p);
    vec2 f = fract(p) - 0.5;
    vec3 n = hash23(id + vec2(seed, seed * 1.37));

    float active = smoothstep(densityGate, min(densityGate + 0.22, 0.999), n.x);
    if (active <= 0.001) {
        return 0.0;
    }

    vec2 center = (n.yz - 0.5) * 0.58;
    float r = 0.14 + 0.15 * fract(n.z * 9.31);
    vec2 d = (f - center) * vec2(0.95, 1.08);
    float rn = clamp(length(d) / r, 0.0, 1.0);
    float dome = sqrt(max(0.0, 1.0 - rn * rn)) * (1.0 - smoothstep(0.75, 1.0, rn));

    float life = 0.65 + 0.35 * sin(t * 0.85 + n.z * 6.28318);
    return dome * active * life;
}

vec2 evalWaterField(vec2 uv, float staticT, float flowT, float staticAmt, float l1Amt, float l2Amt, float densityGate, float densScale) {
    vec3 layer1 = l1Amt > 0.001
            ? slidingDropLayer(uv, flowT, vec2(23.0, 4.3) * densScale, densityGate, 1.3) * l1Amt
            : vec3(0.0);
    vec3 layer2 = l2Amt > 0.001
            ? slidingDropLayer(uv + vec2(4.71, 2.33), flowT * 0.78, vec2(37.0, 6.8) * densScale, min(0.92, densityGate + 0.06), 7.9) * l2Amt
            : vec3(0.0);

    float wiped = clamp(max(layer1.y, layer2.y * 0.90), 0.0, 1.0);

    float staticMask = (1.0 - wiped * 0.92) * staticAmt;
    float s1 = staticMask > 0.001 ? staticMicroBeads(uv, staticT, 54.0 * densScale, densityGate * 0.78, 11.4) * staticMask : 0.0;
    float s2 = staticMask > 0.001 ? staticMicroBeads(uv + vec2(1.9, 5.3), staticT * 0.75, 88.0 * densScale, densityGate * 0.68, 29.1) * staticMask * 0.75 : 0.0;

    float height = max(max(layer1.x, layer2.x * 0.88), max(max(layer1.z, layer2.z), max(s1 * 0.65, s2 * 0.45)));
    return vec2(height, wiped);
}

vec3 rainGlassColor(vec2 sampleOffset, float edgeChill, vec3 surface, float tintCoverage) {
    vec2 screenUv = (gl_FragCoord.xy + sampleOffset) / uResolution;
    float scale = max(DropletScale, 0.35);
    float dens = clamp(Density, 0.2, 2.5);
    float densScale = mix(0.75, 1.32, clamp((dens - 0.2) / 2.3, 0.0, 1.0));
    float densityGate = clamp(0.82 - dens * 0.44, 0.05, 0.78);

    vec2 baseUv = (gl_FragCoord.xy - 0.5 * uResolution) / uResolution.y;
    vec2 rainUv = baseUv / scale;

    float rainAmount = clamp(Amount, 0.0, 1.5);
    float flow = clamp(FlowStrength, 0.0, 1.0);
    float staticAmt = StaticDrops > 0.5 ? clamp(rainAmount * 0.95, 0.0, 1.15) : 0.0;
    float l1Amt = smoothstep(0.08, 0.65, rainAmount) * flow;
    float l2Amt = smoothstep(0.18, 0.85, rainAmount) * flow;

    vec2 water = evalWaterField(rainUv, StaticTime, FlowTime, staticAmt, l1Amt, l2Amt, densityGate, densScale);
    float dropH = water.x;
    float wiped = water.y;

    vec2 eps = vec2(1.1 / (uResolution.y * scale), 0.0);
    float hx = evalWaterField(rainUv + eps, StaticTime, FlowTime, staticAmt, l1Amt, l2Amt, densityGate, densScale).x;
    float hy = evalWaterField(rainUv + eps.yx, StaticTime, FlowTime, staticAmt, l1Amt, l2Amt, densityGate, densScale).x;
    vec2 grad = vec2(hx - dropH, hy - dropH);

    float mistAmt = clamp(MistStrength, 0.0, 1.0);
    float breath = StaticTime * 0.045;
    float macroCloud = fbm(baseUv * 2.2 + vec2(breath * 0.22, -breath * 0.14));
    float fineCloud = fbm(baseUv * 5.8 - vec2(breath * 0.15, breath * 0.20));
    float frostGrain = vnoise(gl_FragCoord.xy * 0.62) * 0.6 + vnoise(gl_FragCoord.xy * 1.45) * 0.4;

    float baseFog = clamp((0.46 + macroCloud * 0.36 + fineCloud * 0.22 + (frostGrain - 0.5) * 0.10) * edgeChill, 0.15, 1.0);
    float dropClear = smoothstep(0.05, 0.26, dropH);
    float trackClear = clamp(wiped * TrailClear, 0.0, 0.96);
    float clearFactor = clamp(max(dropClear, trackClear), 0.0, 1.0);
    float localFog = baseFog * (1.0 - clearFactor) * (0.38 + 0.62 * mistAmt);

    vec2 grainJitter = (vec2(frostGrain, vnoise(gl_FragCoord.xy * 0.62 + 19.3)) - 0.5) * (2.6 * localFog) / uResolution;
    float diffRad = (2.8 + 4.8 * localFog);
    vec2 stepUv = vec2(diffRad) / uResolution;

    vec3 b0 = texture2D(Sampler0, clampUv(screenUv + grainJitter)).rgb;
    vec3 b1 = texture2D(Sampler0, clampUv(screenUv + grainJitter + vec2( stepUv.x,  0.0))).rgb;
    vec3 b2 = texture2D(Sampler0, clampUv(screenUv + grainJitter + vec2(-stepUv.x,  0.0))).rgb;
    vec3 b3 = texture2D(Sampler0, clampUv(screenUv + grainJitter + vec2( 0.0,  stepUv.y))).rgb;
    vec3 b4 = texture2D(Sampler0, clampUv(screenUv + grainJitter + vec2( 0.0, -stepUv.y))).rgb;
    vec3 b5 = texture2D(Sampler0, clampUv(screenUv + grainJitter + vec2( stepUv.x,  stepUv.y) * 0.72)).rgb;
    vec3 b6 = texture2D(Sampler0, clampUv(screenUv + grainJitter + vec2(-stepUv.x,  stepUv.y) * 0.72)).rgb;
    vec3 b7 = texture2D(Sampler0, clampUv(screenUv + grainJitter + vec2( stepUv.x, -stepUv.y) * 0.72)).rgb;
    vec3 b8 = texture2D(Sampler0, clampUv(screenUv + grainJitter + vec2(-stepUv.x, -stepUv.y) * 0.72)).rgb;
    vec3 diffused = (b0 * 2.0 + b1 + b2 + b3 + b4 + b5 + b6 + b7 + b8) / 10.0;

    float luma = dot(diffused, vec3(0.299, 0.587, 0.114));
    vec3 desatFog = mix(diffused, vec3(luma) * vec3(0.96, 0.99, 1.04), localFog * 0.34);
    vec3 steamScatter = mix(vec3(0.68, 0.74, 0.82), vec3(0.92, 0.95, 0.99), clamp(luma * 1.15, 0.0, 1.0));
    vec3 foggyGlass = mix(desatFog, steamScatter, localFog * (0.18 + 0.24 * mistAmt));
    foggyGlass += vec3(0.032, 0.038, 0.048) * localFog * (0.4 + 0.6 * mistAmt);
    foggyGlass += (frostGrain - 0.5) * 0.022 * localFog;

    float refrPower = Refraction * 0.042;
    vec2 refrOffset = -grad * refrPower * (0.75 + 0.45 * dropClear);
    vec2 sharpUv = clampUv(screenUv + refrOffset);

    vec2 disp = refrOffset * 0.12 * dropClear;
    vec3 sharpRefr = vec3(
        texture2D(Sampler2, clampUv(sharpUv + disp)).r,
        texture2D(Sampler2, sharpUv).g,
        texture2D(Sampler2, clampUv(sharpUv - disp)).b
    );

    vec3 wetTrackCol = mix(b0, sharpRefr, clamp(0.45 + 0.50 * TrailClear, 0.0, 0.95));
    vec3 clearCol = mix(wetTrackCol, sharpRefr, dropClear);

    vec3 col = mix(foggyGlass, clearCol, clearFactor);

    if (dropClear > 0.005) {
        vec3 surfN = normalize(vec3(-grad * 26.0, 1.0));
        float topShade = clamp(dot(surfN, normalize(vec3(0.15, 0.85, 0.35))), 0.0, 1.0);
        float botCaustic = pow(clamp(dot(surfN, normalize(vec3(-0.22, -0.82, 0.52))), 0.0, 1.0), 10.0);
        float glint = pow(clamp(dot(surfN, normalize(vec3(-0.28, 0.72, 0.63))), 0.0, 1.0), 28.0);

        col *= (1.0 - topShade * 0.14 * dropClear);
        col += (vec3(0.75, 0.84, 0.95) * (0.14 + luma * 0.25) * botCaustic + vec3(0.95, 0.98, 1.0) * glint * 0.34) * dropClear;
    }

    col *= (1.0 - trackClear * (1.0 - dropClear) * 0.045);

    float sceneLuma = dot(col, vec3(0.2126, 0.7152, 0.0722));
    float tintLuma = dot(surface, vec3(0.2126, 0.7152, 0.0722));
    float darkSurface = 1.0 - smoothstep(0.35, 0.65, tintLuma);
    float contrast = smoothstep(0.30, 0.90, mix(1.0 - sceneLuma, sceneLuma, darkSurface));
    float tint = mix(0.22, 0.72, contrast) * sqrt(tintCoverage) * (1.0 - dropClear * 0.32);
    col = mix(col, surface, tint);
    return clamp(col, 0.0, 1.0);
}

void main() {
    vec3 surface = vec3(1.0);
    vec3 col = rainGlassColor(vec2(0.0), 0.94, surface, 0.0);
    gl_FragColor = vec4(col, 1.0);
}
