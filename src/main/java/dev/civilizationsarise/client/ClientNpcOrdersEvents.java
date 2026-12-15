package dev.civilizationsarise.client;

import com.mojang.blaze3d.platform.InputConstants;
import dev.civilizationsarise.CivilizationsArise;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.InputEvent;
import net.neoforged.neoforge.client.event.RenderGuiEvent;
import org.lwjgl.glfw.GLFW;

@EventBusSubscriber(modid = CivilizationsArise.MOD_ID, value = Dist.CLIENT)
public final class ClientNpcOrdersEvents {
    public static final KeyMapping OPEN_ORDERS = new KeyMapping(
            "key.civilizationsarise.npc_orders", InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_O,
            "key.categories.civilizationsarise");

    private static final int BUTTON_WIDTH = 94;
    private static final int BUTTON_HEIGHT = 18;
    private static final int BUTTON_MARGIN = 6;

    private ClientNpcOrdersEvents() {}

    @SubscribeEvent
    public static void clientTick(ClientTickEvent.Post event) {
        Minecraft minecraft = Minecraft.getInstance();
        // The key opens the same order screen as the small HUD button, even with the mouse captured.
        while (OPEN_ORDERS.consumeClick()) {
            if (minecraft.player != null && minecraft.screen == null) {
                minecraft.setScreen(new NpcOrdersScreen());
            }
        }
    }

    @SubscribeEvent
    public static void renderHud(RenderGuiEvent.Post event) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.player == null || minecraft.screen != null) return;
        // Keep the shortcut in a fixed corner of the scaled HUD so it works at any GUI resolution.
        int x = minecraft.getWindow().getGuiScaledWidth() - BUTTON_WIDTH - BUTTON_MARGIN;
        int y = minecraft.getWindow().getGuiScaledHeight() - BUTTON_HEIGHT - BUTTON_MARGIN;
        int mouseX = (int) (minecraft.mouseHandler.xpos() * minecraft.getWindow().getGuiScaledWidth()
                / minecraft.getWindow().getScreenWidth());
        int mouseY = (int) (minecraft.mouseHandler.ypos() * minecraft.getWindow().getGuiScaledHeight()
                / minecraft.getWindow().getScreenHeight());
        boolean hovered = mouseX >= x && mouseX < x + BUTTON_WIDTH && mouseY >= y && mouseY < y + BUTTON_HEIGHT;
        var graphics = event.getGuiGraphics();
        graphics.fill(x, y, x + BUTTON_WIDTH, y + BUTTON_HEIGHT, hovered ? 0xD0606070 : 0xB0202020);
        graphics.drawCenteredString(minecraft.font, Component.literal("NPC Orders [O]"),
                x + BUTTON_WIDTH / 2, y + 5, 0xFFFFFF);
    }

    @SubscribeEvent
    public static void mouseButton(InputEvent.MouseButton.Pre event) {
        if (event.getButton() != GLFW.GLFW_MOUSE_BUTTON_LEFT || event.getAction() != GLFW.GLFW_PRESS) return;
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.player == null || minecraft.screen != null) return;
        int x = minecraft.getWindow().getGuiScaledWidth() - BUTTON_WIDTH - BUTTON_MARGIN;
        int y = minecraft.getWindow().getGuiScaledHeight() - BUTTON_HEIGHT - BUTTON_MARGIN;
        int mouseX = (int) (minecraft.mouseHandler.xpos() * minecraft.getWindow().getGuiScaledWidth()
                / minecraft.getWindow().getScreenWidth());
        int mouseY = (int) (minecraft.mouseHandler.ypos() * minecraft.getWindow().getGuiScaledHeight()
                / minecraft.getWindow().getScreenHeight());
        if (mouseX >= x && mouseX < x + BUTTON_WIDTH && mouseY >= y && mouseY < y + BUTTON_HEIGHT) {
            // Consume the click so it opens the orders screen instead of also attacking/interacting.
            event.setCanceled(true);
            minecraft.setScreen(new NpcOrdersScreen());
        }
    }
}
