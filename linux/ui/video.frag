#version 440
layout(location = 0) in vec2 at;
layout(location = 0) out vec4 color;
layout(std140, binding = 0) uniform Values { mat4 matrix; float opacity; float bt709; float fullRange; float interleaved; };
layout(binding = 1) uniform sampler2D planeY;
layout(binding = 2) uniform sampler2D planeU; // or both colours
layout(binding = 3) uniform sampler2D planeV;
void main()
{
    float y = texture(planeY, at).r;
    vec2 first = texture(planeU, at).rg;
    vec2 c = (interleaved > 0.5 ? first : vec2(first.r, texture(planeV, at).r)) - 128.0 / 255.0;
    if (fullRange < 0.5) {
        y = (y - 16.0 / 255.0) * 255.0 / 219.0;
        c *= 255.0 / 224.0;
    }
    vec3 rgb = bt709 > 0.5
        ? vec3(y + 1.5748 * c.y, y - 0.1873 * c.x - 0.4681 * c.y, y + 1.8556 * c.x)
        : vec3(y + 1.402 * c.y, y - 0.3441 * c.x - 0.7141 * c.y, y + 1.772 * c.x);
    color = vec4(clamp(rgb, 0.0, 1.0), 1.0) * opacity;
}
