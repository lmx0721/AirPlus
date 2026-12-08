#version 120

// 地平线雾化带：只在贴着地平线的窄带内把天空淡入地形雾色，消除天空与远处
// 地形雾色的硬接缝。像素世界仰角 = atan((2*fragY/res.y - 1) * tanHalfFovY) - pitch
//（gl_FragCoord.y 原点在屏幕底部；pitch 向下为正）。
// 带 |elevation| < 0.05 rad 全雾色，向上下两侧到 ±0.20 rad（约 11°）渐变为全透。
// 地平线以下不再整片填雾：虚空（地形未覆盖）区域直接露出天空预设，
// 天空预设完整覆盖上半与下半球，不再出现「只有上半部分天空」。
uniform vec2 u_resolution;
uniform float u_pitch;
uniform float u_tanHalf;
uniform vec3 u_fogColor;
uniform float u_strength;

void main() {
    float elevation = atan((2.0 * gl_FragCoord.y / u_resolution.y - 1.0) * u_tanHalf) - u_pitch;
    float fade = (1.0 - smoothstep(0.05, 0.20, abs(elevation))) * u_strength;
    gl_FragColor = vec4(u_fogColor, fade);
}
