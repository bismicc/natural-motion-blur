#version 330

uniform sampler2D MainSampler;
uniform sampler2D MainDepthSampler;

layout(std140) uniform VelocityBlurUniforms {
    mat4 mvInverse;
    mat4 projInverse;
    mat4 prevModelView;
    mat4 prevProjection;
    vec4 cameraDelta;
    vec2 view_res;
    float blendFactor;
    int sampleCount;
    int blurProfile;
    int useDepth;
    int zZeroToOne;
    int flipTextureY;
};

in vec2 texCoord;
out vec4 color;

vec3 reproject(vec3 screenPos) {
    // Backends with a top left texture origin report texCoord.y = 0 at the top of the screen
    float ndcY = (flipTextureY == 1) ? 1.0 - screenPos.y * 2.0 : screenPos.y * 2.0 - 1.0;
    vec2 ndcXY = vec2(screenPos.x * 2.0 - 1.0, ndcY);
    // OpenGL backends store clip space depth in -1..1, VulkanMod uses 0..1
    float ndcZ = (zZeroToOne == 1) ? screenPos.z : screenPos.z * 2.0 - 1.0;
    vec4 viewPos4 = projInverse * vec4(ndcXY, ndcZ, 1.0);
    vec3 viewPos = viewPos4.xyz / viewPos4.w;
    vec3 worldPos = (mvInverse * vec4(viewPos, 1.0)).xyz + cameraDelta.xyz;
    vec4 prevClip = prevProjection * (prevModelView * vec4(worldPos, 1.0));
    vec2 prevNdc = prevClip.xy / prevClip.w;
    float prevY = (flipTextureY == 1) ? 0.5 - prevNdc.y * 0.5 : prevNdc.y * 0.5 + 0.5;
    return vec3(prevNdc.x * 0.5 + 0.5, prevY, prevClip.z / prevClip.w * 0.5 + 0.5);
}

vec2 clampLength(vec2 velocity) {
    float lenSq = dot(velocity, velocity);
    return (lenSq > 0.16) ? velocity * (0.4 * inversesqrt(lenSq)) : velocity;
}

float noise(vec2 pos) {
    return fract(52.9829189 * fract(0.06711056 * pos.x + 0.00583715 * pos.y));
}

float blackmanSincWeight(float u) {
    float z = 1.89 * u;
    float sinc = abs(z) < 0.0001 ? 1.0 : sin(3.141592653589793 * z) / (3.141592653589793 * z);
    return sinc * (0.42 + 0.5 * cos(3.141592653589793 * u) + 0.08 * cos(6.28318530718 * u));
}

void main() {
    ivec2 viewSizeI = ivec2(view_res);
    ivec2 maxTexel = viewSizeI - ivec2(1);
    ivec2 texel = clamp(ivec2(texCoord * view_res), ivec2(0), maxTexel);
    float depth = texelFetch(MainDepthSampler, texel, 0).x;

    // Iris hand fix
    if (depth < 0.56) {color = texture(MainSampler, texCoord); return;}
    // Depth blend inconsistency fix
    float dilatedDepth = depth;
    dilatedDepth = min(dilatedDepth, texelFetch(MainDepthSampler, clamp(texel + ivec2( 1,  0), ivec2(0), maxTexel), 0).x);
    dilatedDepth = min(dilatedDepth, texelFetch(MainDepthSampler, clamp(texel + ivec2(-1,  0), ivec2(0), maxTexel), 0).x);
    dilatedDepth = min(dilatedDepth, texelFetch(MainDepthSampler, clamp(texel + ivec2( 0,  1), ivec2(0), maxTexel), 0).x);
    dilatedDepth = min(dilatedDepth, texelFetch(MainDepthSampler, clamp(texel + ivec2( 0, -1), ivec2(0), maxTexel), 0).x);
    // Camera blur with depth blur cancellation
    vec2 velFull   = texCoord - reproject(vec3(texCoord, dilatedDepth)).xy;
    vec2 velCamera = texCoord - reproject(vec3(texCoord, 1.0)).xy;
    float camMag   = dot(velCamera, velCamera);
    vec2 velocity  = clampLength(camMag > 1e-12 ? velFull - velCamera * (clamp(dot(velFull, velCamera), 0.0, camMag) / camMag) : velFull);

    float speed = length(velocity);
    int baseSamples = clamp(int(ceil(speed * float(sampleCount))), 4, sampleCount);
    bool isWeighted = blurProfile == 1;
    int samples = isWeighted ? clamp(int(ceil(float(baseSamples) * 1.35)), 6, max(6, int(ceil(float(sampleCount) * 1.35)))) : baseSamples;

    vec2 stepSize = blendFactor * velocity * (isWeighted ? 3.64 * 0.96 : 1.0) / float(samples);
    float centerOffset = -float(samples) * 0.5;
    vec2 seed = texCoord * view_res;
    vec3 sum = vec3(0.0);
    float totalWeight = 0.0;

    for (int i = 0; i < samples; i++) {
        float fi = float(i);
        float jitter = noise(seed + vec2(fi, fi * 1.4));
        float offset = fi + centerOffset + jitter;
        vec2 pos = texCoord + offset * stepSize;
        vec3 c = texture(MainSampler, pos).rgb;
        if (isWeighted) {
            float weight = blackmanSincWeight(offset * 2.0 / float(samples));
            sum += pow(max(c, vec3(0.0)), vec3(2.2)) * weight;
            totalWeight += weight;
        } else {
            sum += c * c;
            totalWeight += 1.0;
        }
    }

    if (totalWeight <= 0.0001) {
        color = texture(MainSampler, texCoord);
    } else if (isWeighted) {
        color = vec4(pow(clamp(sum / totalWeight, vec3(0.0), vec3(1.0)), vec3(1.0 / 2.2)), 1.0);
    } else {
        color = vec4(sqrt(sum / totalWeight), 1.0);
    }
}
