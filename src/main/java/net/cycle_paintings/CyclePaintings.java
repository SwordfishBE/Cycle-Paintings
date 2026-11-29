package net.cycle_paintings;

import java.util.IdentityHashMap;
import java.util.Map;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.fabric.api.event.player.UseEntityCallback;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.core.component.DataComponents;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.permissions.PermissionCheck;
import net.minecraft.server.permissions.Permissions;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.decoration.painting.Painting;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class CyclePaintings implements ModInitializer {
    public static final String MOD_ID = "cycle_paintings";
    static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);
    private static final Map<MinecraftServer, PaintingCycle> CYCLES = new IdentityHashMap<>();

    @Override
    public void onInitialize() {
        ServerLifecycleEvents.SERVER_STARTED.register(CyclePaintings::reload);
        ServerLifecycleEvents.END_DATA_PACK_RELOAD.register((server, resources, success) -> {
            if (success) reload(server);
        });
        ServerLifecycleEvents.SERVER_STOPPED.register(CYCLES::remove);
        UseEntityCallback.EVENT.register((player, world, hand, entity, hit) -> cycleEntity(player, world, hand, entity));
        UseBlockCallback.EVENT.register(FastPaintingsCompat::interact);
        CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) ->
                dispatcher.register(Commands.literal(MOD_ID)
                        .requires(Commands.hasPermission(new PermissionCheck.Require(Permissions.COMMANDS_GAMEMASTER)))
                        .then(Commands.literal("reload").executes(context -> {
                            var source = context.getSource();
                            if (reload(source.getServer())) {
                                source.sendSuccess(() -> Component.literal("[Cycle Paintings] Configuration reloaded."), false);
                                return 1;
                            }
                            source.sendFailure(Component.literal("[Cycle Paintings] Reload failed. Previous settings remain active; check the server log."));
                            return 0;
                        }))));
        String version = FabricLoader.getInstance().getModContainer(MOD_ID).orElseThrow()
                .getMetadata().getVersion().getFriendlyString();
        LOGGER.info("[Cycle Paintings] Mod initialized. Version: {}", version);
    }

    private static boolean reload(MinecraftServer server) {
        var result = ModConfig.loadResult(FabricLoader.getInstance().getConfigDir().resolve(MOD_ID + ".json"));
        if (result.success() || !CYCLES.containsKey(server)) {
            CYCLES.put(server, new PaintingCycle(server.registryAccess().lookupOrThrow(Registries.PAINTING_VARIANT), result.config()));
        }
        return result.success();
    }

    static PaintingCycle cycle(Level level) { return CYCLES.get(level.getServer()); }

    static ModConfig configForEditing() throws java.io.IOException {
        return ModConfig.forEditing(FabricLoader.getInstance().getConfigDir().resolve(MOD_ID + ".json"));
    }

    // An integrated server caller schedules this on the server thread; menu drafts are immutable.
    static Component saveEditedConfig(ModConfig edited, MinecraftServer server) {
        try {
            var replacement = server == null ? null : new PaintingCycle(
                    server.registryAccess().lookupOrThrow(Registries.PAINTING_VARIANT), edited);
            ModConfig.save(FabricLoader.getInstance().getConfigDir().resolve(MOD_ID + ".json"), edited);
            if (server != null) CYCLES.put(server, replacement);
            return Component.literal(server == null
                    ? "Configuration saved. Changes apply when you open a singleplayer world."
                    : "Configuration saved and applied.");
        } catch (java.io.IOException | RuntimeException exception) {
            LOGGER.warn("[Cycle Paintings] Could not save configuration. Previous settings remain active.", exception);
            return Component.literal("Could not save configuration. Previous settings remain active; check the log.");
        }
    }

    static boolean canCycle(Player player, InteractionHand hand) {
        return !player.isSpectator() && player.mayBuild() && player.getItemInHand(hand).is(Items.PAINTING);
    }

    static InteractionResult cycleEntity(Player player, Level level, InteractionHand hand, Entity entity) {
        if (!canCycle(player, hand) || !(entity instanceof Painting painting)) return InteractionResult.PASS;
        // Vanilla clients already send the interaction packet. All changes belong to the server.
        if (level.isClientSide()) return InteractionResult.PASS;
        var cycle = cycle(level);
        if (cycle == null || painting.isRemoved()) return InteractionResult.PASS;
        var next = cycle.next(painting.getVariant(), player.isShiftKeyDown());
        if (next == null) return InteractionResult.PASS;
        painting.setComponent(DataComponents.PAINTING_VARIANT, next);
        return InteractionResult.SUCCESS;
    }
}
