package net.natural.motionblur;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.resources.Identifier;
import net.natural.motionblur.config.CommandManager;
import net.natural.motionblur.config.ConfigManager;
import net.natural.motionblur.config.EventManager;
import net.natural.motionblur.config.KeybindingManager;
import net.natural.motionblur.recording.RecordingShaderManager;

public class NaturalMotionBlurMod implements ClientModInitializer {
    public static final String ID = "naturalmotionblur";
    private static final boolean VULKAN_MOD_LOADED = FabricLoader.getInstance().isModLoaded("vulkanmod");

    @Override
    public void onInitializeClient() {
        ConfigManager.loadConfig();
        KeybindingManager.registerKeybindings();
        CommandManager.registerCommands();
        EventManager.registerEvents();

        Runtime.getRuntime().addShutdownHook(new Thread(RecordingShaderManager::destroy,
                "nmb-recording-output-cleanup"));
    }

    public static boolean isVulkanModLoaded() {
        return VULKAN_MOD_LOADED;
    }

    public static Identifier createIdentifier(String path) {
        return Identifier.fromNamespaceAndPath(ID, path);
    }
}
