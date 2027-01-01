#version 440
layout(location = 0) in vec4 place;
layout(location = 1) in vec2 from;
layout(location = 0) out vec2 at;
layout(std140, binding = 0) uniform Values { mat4 matrix; float opacity; float bt709; float fullRange; float interleaved; };
void main()
{
    at = from;
    gl_Position = matrix * place;
}
