package net.natural.motionblur.config;

import net.natural.motionblur.NaturalMotionBlurMod;

public class ConfigEntries {
    public boolean enabled = true;
    public boolean refreshRateScaling = true;
    public float motionBlurStrength = 1.0F;

    public transient boolean recordingOverlayEnabled = false;
    public int recordingOverlayTargetFPS = 60;

    public enum BlurAlgorithm {VELOCITY_BASED, FRAME_BLENDING, HYBRID_BLENDING, ACCUMULATION_MAX, ACCUMULATION_MIX}
    public BlurAlgorithm blurAlgorithm = BlurAlgorithm.VELOCITY_BASED;

    public enum BlurProfile {UNIFORM, WEIGHTED}
    public BlurProfile blurProfile = BlurProfile.UNIFORM;

    // VulkanMod has no OpenGL post chain support, so temporal algorithms fall back to velocity blur
    public BlurAlgorithm getEffectiveBlurAlgorithm() {
        if (NaturalMotionBlurMod.isVulkanModLoaded() && blurAlgorithm != BlurAlgorithm.VELOCITY_BASED) {
            return BlurAlgorithm.VELOCITY_BASED;
        }
        return blurAlgorithm;
    }

    public boolean usesVelocityBlur() {
        BlurAlgorithm algorithm = getEffectiveBlurAlgorithm();
        return algorithm == BlurAlgorithm.VELOCITY_BASED || algorithm == BlurAlgorithm.HYBRID_BLENDING;
    }

    public boolean allowsRefreshRateScaling() {return getEffectiveBlurAlgorithm() == BlurAlgorithm.VELOCITY_BASED;}
    public float getEffectiveMotionBlurStrength() {return motionBlurStrength;}
    public boolean showsStrengthSlider() {return true;}
}
