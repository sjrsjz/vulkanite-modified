#ifndef VULKANITE_ENTITY_PBR_GLSL
#define VULKANITE_ENTITY_PBR_GLSL

layout(set = 0, binding = 8) uniform texture2D vltEntityPbrImages[];
layout(set = 0, binding = 9) uniform sampler vltEntityPbrSampler;
layout(std430, set = 0, binding = 10) readonly buffer VltEntityPbrIndices {
    uint slots[256];
} vltEntityPbrIndices;

// Slot matches entityTextures. Normal and specular image indices are one-based.
// Zero means the map is unavailable, so the caller should use its material default.
uvec2 vltEntityPbrMapIndices(uint slot) {
    uint indices = vltEntityPbrIndices.slots[slot];
    return uvec2(indices & 0xffffu, indices >> 16u);
}

// Use a nonzero index to construct the sampler directly at the texture instruction.
#define vltEntityPbrMap(index) nonuniformEXT(sampler2D(vltEntityPbrImages[(index) - 1u], vltEntityPbrSampler))

#endif
