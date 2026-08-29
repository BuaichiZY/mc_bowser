package cn.mcbowser.item;

import cn.mcbowser.network.DisplayControlLocks;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.component.TooltipDisplay;
import net.minecraft.world.level.Level;

import java.util.Optional;
import java.util.function.Consumer;

/** A single-display remote whose binding is stored directly on its item stack. */
public final class RemoteControlItem extends Item {
    private static final String DIMENSION_KEY = "McBowserRemoteDimension";
    private static final String POSITION_KEY = "McBowserRemotePosition";

    public RemoteControlItem(Properties properties) {
        super(properties);
    }

    @Override
    public InteractionResult use(Level level, Player player, InteractionHand hand) {
        if (player instanceof ServerPlayer serverPlayer) {
            DisplayControlLocks.requestRemoteControl(serverPlayer, player.getItemInHand(hand));
        }
        return level.isClientSide() ? InteractionResult.SUCCESS : InteractionResult.SUCCESS_SERVER;
    }

    public static void bind(ItemStack stack, Identifier dimension, BlockPos origin) {
        CustomData.update(DataComponents.CUSTOM_DATA, stack, tag -> {
            tag.putString(DIMENSION_KEY, dimension.toString());
            tag.putLong(POSITION_KEY, origin.asLong());
        });
    }

    public static boolean unbind(ItemStack stack) {
        Optional<Binding> existing = binding(stack);
        if (existing.isEmpty()) return false;
        CustomData.update(DataComponents.CUSTOM_DATA, stack, tag -> {
            tag.remove(DIMENSION_KEY);
            tag.remove(POSITION_KEY);
        });
        return true;
    }

    public static Optional<Binding> binding(ItemStack stack) {
        CustomData data = stack.get(DataComponents.CUSTOM_DATA);
        if (data == null || data.isEmpty()) return Optional.empty();
        CompoundTag tag = data.copyTag();
        Identifier dimension = Identifier.tryParse(tag.getStringOr(DIMENSION_KEY, ""));
        if (dimension == null || !tag.contains(POSITION_KEY)) return Optional.empty();
        return Optional.of(new Binding(dimension, BlockPos.of(tag.getLongOr(POSITION_KEY, 0L))));
    }

    @Override
    public boolean isFoil(ItemStack stack) {
        return binding(stack).isPresent();
    }

    @Override
    public void appendHoverText(ItemStack stack, TooltipContext context, TooltipDisplay display,
                                Consumer<Component> tooltip, TooltipFlag flag) {
        Optional<Binding> binding = binding(stack);
        if (binding.isPresent()) {
            Binding target = binding.get();
            tooltip.accept(Component.translatable("item.mc_bowser.remote_control.bound",
                    target.origin().getX(), target.origin().getY(), target.origin().getZ(),
                    target.dimension().toString()).withStyle(ChatFormatting.GREEN));
        } else {
            tooltip.accept(Component.translatable("item.mc_bowser.remote_control.unbound")
                    .withStyle(ChatFormatting.GRAY));
        }
        tooltip.accept(Component.translatable("item.mc_bowser.remote_control.hint")
                .withStyle(ChatFormatting.DARK_GRAY));
    }

    public record Binding(Identifier dimension, BlockPos origin) {}
}
