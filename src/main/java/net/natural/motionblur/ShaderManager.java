package net.natural.motionblur;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.resource.GraphicsResourceAllocator;
import net.minecraft.client.Minecraft;
import net.natural.motionblur.config.ConfigEntries;
import net.natural.motionblur.config.ConfigManager;
import net.natural.motionblur.shader.BlurStrengthCalculator;
import net.natural.motionblur.shader.CameraState;
import net.natural.motionblur.shader.FrameBlendingManager;
import net.natural.motionblur.shader.FrameTimer;
import net.natural.motionblur.shader.VelocityBlurRenderer;
import org.joml.Matrix4f;

public class ShaderManager {

    private static final FrameTimer frameTimer = new FrameTimer();
    private static final CameraState cameraState = new CameraState();
    private static final BlurStrengthCalculator strengthCalc = new BlurStrengthCalculator();

    private static GraphicsResourceAllocator frameAllocator = null;
    private static boolean deferredTemporalBlurApplied = false;

    private enum BlurPass { NORMAL_PRE, SPECIAL_F5, NORMAL_POST }

    public static void captureAllocator(GraphicsResourceAllocator allocator) { frameAllocator = allocator; }
    public static void clearFrameAllocator() { frameAllocator = null; }

    public static void beginFrame() {
        frameTimer.beginFrame();
        deferredTemporalBlurApplied = false;
    }

    public static float getCurrentFPS() { return frameTimer.getFPS(); }

    public static void invalidate() {
        deferredTemporalBlurApplied = false;
        FrameBlendingManager.invalidate();
    }

    public static void setFrameMotionBlur(Matrix4f modelView, Matrix4f prevModelView,
                                          Matrix4f projection, Matrix4f prevProjection,
                                          float dx, float dy, float dz) {
        cameraState.setFrame(modelView, prevModelView, projection, prevProjection, dx, dy, dz);
    }

    public static void applyPreEntityBlur()          { if (shouldRun()) applyBlurInternal(BlurPass.NORMAL_PRE,  true);  }
    public static void applyF5EntityRideBlur()       { if (shouldRun()) applyBlurInternal(BlurPass.SPECIAL_F5,  true);  }
    public static void applyPostRenderVelocityOnly() { if (shouldRun()) applyBlurInternal(BlurPass.NORMAL_POST, false); }

    public static void applyDeferredTemporalBlur() {
        if (deferredTemporalBlurApplied || frameAllocator == null || !shouldRun()) return;

        // Temporal passes remain on the OpenGL post chain path
        if (NaturalMotionBlurMod.isVulkanModLoaded()) return;

        ConfigEntries config = ConfigManager.getConfig();
        switch (config.blurAlgorithm) {
            case FRAME_BLENDING, HYBRID_BLENDING -> {
                applyFrameBlendingInternal();
                deferredTemporalBlurApplied = true;
            }
            case ACCUMULATION_MAX -> {
                FrameBlendingManager.applyAccumulationMax(
                        frameAllocator, config.getEffectiveMotionBlurStrength());
                deferredTemporalBlurApplied = true;
            }
            case ACCUMULATION_MIX -> {
                FrameBlendingManager.applyAccumulationMix(
                        frameAllocator, config.getEffectiveMotionBlurStrength());
                deferredTemporalBlurApplied = true;
            }
            default -> {}
        }
    }

    private static boolean shouldRun() {
        ConfigEntries config = ConfigManager.getConfig();
        return config.enabled && config.getEffectiveMotionBlurStrength() != 0;
    }

    private static void applyBlurInternal(BlurPass pass, boolean includeTemporal) {
        if (frameAllocator == null) return;

        ConfigEntries config = ConfigManager.getConfig();
        Minecraft client = Minecraft.getInstance();
        ConfigEntries.BlurAlgorithm algorithm = config.getEffectiveBlurAlgorithm();

        // Temporal algorithms skip the pre-entity velocity pass on OpenGL
        if (includeTemporal) {
            if (algorithm == ConfigEntries.BlurAlgorithm.FRAME_BLENDING) return;
            if (algorithm == ConfigEntries.BlurAlgorithm.ACCUMULATION_MAX) return;
            if (algorithm == ConfigEntries.BlurAlgorithm.ACCUMULATION_MIX) return;
        } else if (!config.usesVelocityBlur()) {
            return;
        }

        BlurStrengthCalculator.Result blur = calculateVelocityBlur(config);
        RenderTarget target = client.getMainRenderTarget();
        int profile = config.blurProfile.ordinal();

        switch (pass) {
            case NORMAL_PRE -> VelocityBlurRenderer.applyPreEntity(
                    target, frameAllocator, cameraState, blur.strength(), blur.sampleAmount(), profile);
            case SPECIAL_F5 -> VelocityBlurRenderer.applyF5EntityRide(
                    target, frameAllocator, cameraState, blur.strength(), blur.sampleAmount(), profile);
            case NORMAL_POST -> VelocityBlurRenderer.applyPostRender(
                    target, frameAllocator, cameraState, blur.strength(), blur.sampleAmount(), profile);
        }
    }

    private static void applyFrameBlendingInternal() {
        if (frameAllocator == null) return;
        if (NaturalMotionBlurMod.isVulkanModLoaded()) return;
        ConfigEntries config = ConfigManager.getConfig();
        FrameBlendingManager.applyFrameBlending(
                frameAllocator,
                frameTimer.getFPS(),
                frameTimer.getRefreshRate(),
                config.getEffectiveMotionBlurStrength());
    }

    private static BlurStrengthCalculator.Result calculateVelocityBlur(ConfigEntries config) {
        float fps = frameTimer.getFPS();
        int refreshRate = frameTimer.getRefreshRate();

        if (config.getEffectiveBlurAlgorithm() == ConfigEntries.BlurAlgorithm.HYBRID_BLENDING) {
            float fillerStrength = FrameBlendingManager.getHybridVelocityStrength(
                    fps, refreshRate, config.getEffectiveMotionBlurStrength());
            int sampleAmount = Math.max(100, Math.round(100.0f * fillerStrength));
            return new BlurStrengthCalculator.Result(fillerStrength, sampleAmount);
        }

        return strengthCalc.calculate(
                config.getEffectiveMotionBlurStrength(),
                fps,
                refreshRate,
                config.refreshRateScaling && config.allowsRefreshRateScaling());
    }
}
