#version 300 es
precision highp float;
precision highp sampler3D;

in vec2 vTexCoord;
out vec4 fragColor;

uniform sampler2D uInputTexture;
uniform sampler3D uLutTexture;
uniform int uHasLut;
uniform float uLutIntensity;
uniform float uExposure;
uniform float uContrast;
uniform float uSaturation;
uniform float uSmoothSkin;
uniform vec2 uTexelSize;

vec3 skinSmooth(vec2 uv, vec3 centerColor) {
    if (uSmoothSkin <= 0.01) return centerColor;
    vec3 sum = centerColor;
    float weightSum = 1.0;
    vec2 offsets[8] = vec2[](
        vec2(-2.0, -2.0), vec2(0.0, -2.0), vec2(2.0, -2.0),
        vec2(-2.0,  0.0),                   vec2(2.0,  0.0),
        vec2(-2.0,  2.0), vec2(0.0,  2.0), vec2(2.0,  2.0)
    );
    for (int i = 0; i < 8; i++) {
        vec3 sampleCol = texture(uInputTexture, uv + offsets[i] * uTexelSize * 1.5).rgb;
        float colorDiff = distance(centerColor, sampleCol);
        float w = exp(-colorDiff * colorDiff * 35.0);
        sum += sampleCol * w;
        weightSum += w;
    }
    return mix(centerColor, sum / weightSum, uSmoothSkin * 0.75);
}

void main() {
    vec4 base = texture(uInputTexture, vTexCoord);
    vec3 color = skinSmooth(vTexCoord, base.rgb);

    color *= pow(2.0, uExposure);
    color = (color - 0.5) * uContrast + 0.5;

    float luma = dot(color, vec3(0.2126, 0.7152, 0.0722));
    color = mix(vec3(luma), color, uSaturation);
    color = clamp(color, 0.0, 1.0);

    vec3 finalColor = color;
    if (uHasLut == 1) {
        vec3 lutSize = vec3(textureSize(uLutTexture, 0));
        vec3 scale = (lutSize - 1.0) / lutSize;
        vec3 offset = 1.0 / (2.0 * lutSize);
        vec3 lutColor = texture(uLutTexture, color * scale + offset).rgb;
        finalColor = mix(color, lutColor, uLutIntensity);
    }
    fragColor = vec4(finalColor, base.a);
}
