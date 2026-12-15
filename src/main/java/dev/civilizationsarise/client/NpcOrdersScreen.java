package dev.civilizationsarise.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

public final class NpcOrdersScreen extends Screen {
    public NpcOrdersScreen() {
        super(Component.literal("NPC Orders"));
    }

    @Override
    protected void init() {
        // The buttons send the same server commands as /civs order, so mouse and chat controls stay in sync.
        int buttonWidth = 150;
        int x = (this.width - buttonWidth) / 2;
        int y = this.height / 2 - 36;
        this.addRenderableWidget(Button.builder(Component.literal("Stop following"), button -> sendOrder("stop"))
                .bounds(x, y, buttonWidth, 20).build());
        this.addRenderableWidget(Button.builder(Component.literal("Follow me"), button -> sendOrder("follow"))
                .bounds(x, y + 25, buttonWidth, 20).build());
        this.addRenderableWidget(Button.builder(Component.literal("Follow in formation"), button -> sendOrder("formation"))
                .bounds(x, y + 50, buttonWidth, 20).build());
        this.addRenderableWidget(Button.builder(Component.literal("Close"), button -> this.onClose())
                .bounds(x, y + 78, buttonWidth, 20).build());
    }

    private void sendOrder(String order) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.player != null) minecraft.player.connection.sendCommand("civs order " + order);
        this.onClose();
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        this.renderBackground(graphics, mouseX, mouseY, partialTick);
        super.render(graphics, mouseX, mouseY, partialTick);
        graphics.drawCenteredString(this.font, this.title, this.width / 2, this.height / 2 - 62, 0xFFFFFF);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
