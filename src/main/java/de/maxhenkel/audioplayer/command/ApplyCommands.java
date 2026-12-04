package de.maxhenkel.audioplayer.command;

import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import de.maxhenkel.admiral.annotations.*;
import de.maxhenkel.audioplayer.api.AudioPlayerModule;
import de.maxhenkel.audioplayer.api.data.AudioFileMetadata;
import de.maxhenkel.audioplayer.audioloader.AudioData;
import de.maxhenkel.audioplayer.audioloader.AudioStorageManager;
import de.maxhenkel.audioplayer.lang.Lang;
import de.maxhenkel.audioplayer.permission.AudioPlayerPermissions;
import de.maxhenkel.audioplayer.audioplayback.PlayerType;
import de.maxhenkel.configbuilder.entry.ConfigEntry;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.NonNullList;
import net.minecraft.core.component.DataComponents;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.ItemStackTemplate;
import net.minecraft.world.item.component.BundleContents;
import net.minecraft.world.item.component.ItemContainerContents;
import net.minecraft.world.level.block.entity.ShulkerBoxBlockEntity;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;

@Command("audioplayer")
@RequiresFabricPermission(value = AudioPlayerPermissions.APPLY_PERMISSION, level = 0)
public class ApplyCommands {

    @Command("apply")
    public void apply(CommandContext<CommandSourceStack> context, @Name("audio") AudioFileMetadata audio, @OptionalArgument @Name("custom_name") String customName) throws CommandSyntaxException {
        applyBulk(context, AudioData.withSoundAndRange(audio.getAudioId(), null), customName);
    }

    @Command("range")
    public void range(CommandContext<CommandSourceStack> context, @OptionalArgument @Name("range") @Min("0") Float range) throws CommandSyntaxException {
        if (range == null) {
            getRange(context);
            return;
        }

        setRange(context, range);
    }

    @Command({"range", "reset"})
    public void range(CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
        setRange(context, null);
    }

    private static void setRange(CommandContext<CommandSourceStack> context, @Nullable Float range) throws CommandSyntaxException {
        int amount = forEachHeldAudioItem(context, AudioData::of, (itemStack, data) -> {
            Optional<AudioPlayerModule> module = data.getModule(AudioPlayerModule.KEY);
            if (module.isEmpty()) {
                return false;
            }
            AudioPlayerModule oldMod = module.get();
            AudioPlayerModule mod = new AudioPlayerModule(oldMod.getSoundId(), range);
            data.setModule(AudioPlayerModule.KEY, mod);
            data.saveToItem(itemStack);
            return true;
        });
        sendUpdateFeedBack(context, amount);
    }

    private void getRange(CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
        ServerPlayer player = context.getSource().getPlayerOrException();
        ItemStack itemInHand = player.getItemInHand(InteractionHand.MAIN_HAND);

        AudioData data = AudioData.of(itemInHand);
        if (data == null) {
            context.getSource().sendFailure(Lang.translatable("audioplayer.item_no_audio"));
            return;
        }

        Optional<AudioPlayerModule> module = data.getModule(AudioPlayerModule.KEY);
        if (module.isEmpty()) {
            context.getSource().sendFailure(Lang.translatable("audioplayer.item_no_audio"));
            return;
        }

        Float rangeOverride = module.get().getRange();
        PlayerType playerType = PlayerType.fromItemStack(itemInHand);
        if (rangeOverride == null && playerType == null) { // if explicit range AND player type don't exist then do failure
            context.getSource().sendFailure(Lang.translatable("audioplayer.no_valid_item_in_hand"));
            return;
        }

        float currentRange = playerType != null ? data.getRange(playerType) : rangeOverride;

        context.getSource().sendSuccess(() -> Lang.translatable("audioplayer.current_range", currentRange), false);
    }

    private static <T> int forEachHeldAudioItem(CommandContext<CommandSourceStack> context, Function<ItemStack, T> shouldProcess, ApplyFunction<T> process) throws CommandSyntaxException {
        ServerPlayer player = context.getSource().getPlayerOrException();
        ItemStack itemInHand = player.getItemInHand(InteractionHand.MAIN_HAND);

        BundleContents bundle = itemInHand.get(DataComponents.BUNDLE_CONTENTS);
        if (bundle != null) {
            List<ItemStack> bundleContents = bundle.itemCopies().toList();
            int amount = 0;
            for (ItemStack itemStack : bundleContents) {
                T value = shouldProcess.apply(itemStack);
                if (value == null) {
                    continue;
                }
                if (!process.apply(itemStack, value)) {
                    continue;
                }
                amount++;
            }
            itemInHand.set(DataComponents.BUNDLE_CONTENTS, new BundleContents(bundleContents.stream().map(ItemStackTemplate::fromNonEmptyStack).toList()));
            return amount;
        }

        ItemContainerContents contents = itemInHand.get(DataComponents.CONTAINER);
        if (contents != null) {
            NonNullList<ItemStack> shulkerContents = NonNullList.withSize(ShulkerBoxBlockEntity.CONTAINER_SIZE, ItemStack.EMPTY);
            contents.copyInto(shulkerContents);
            int amount = 0;
            for (ItemStack itemStack : shulkerContents) {
                T value = shouldProcess.apply(itemStack);
                if (value == null) {
                    continue;
                }
                if (!process.apply(itemStack, value)) {
                    continue;
                }
                amount++;
            }
            itemInHand.set(DataComponents.CONTAINER, ItemContainerContents.fromItems(shulkerContents));
            return amount;
        }

        T value = shouldProcess.apply(itemInHand);
        if (value == null) {
            return -1;
        }
        process.apply(itemInHand, value);
        return 1;
    }

    private static void applyBulk(CommandContext<CommandSourceStack> context, AudioData data, @Nullable String customName) throws CommandSyntaxException {
        UUID id = data.getActualSoundId();
        if (id == null || !AudioStorageManager.instance().checkSoundExists(id)) {
            context.getSource().sendFailure(Lang.translatable("audioplayer.no_audio_file_id_found", id == null ? "N/A" : id.toString()));
            return;
        }
        int amount = forEachHeldAudioItem(context, PlayerType::fromItemStack, (itemStack, playerType) -> applyToSingleItem(itemStack, playerType, data, customName));
        sendUpdateFeedBack(context, amount);
    }

    private static void sendUpdateFeedBack(CommandContext<CommandSourceStack> context, int amount) {
        if (amount < 0) {
            context.getSource().sendFailure(Lang.translatable("audioplayer.no_valid_item_in_hand"));
        } else if (amount == 0) {
            context.getSource().sendFailure(Lang.translatable("audioplayer.no_valid_items_found"));
        } else if (amount == 1) {
            context.getSource().sendSuccess(() -> Lang.translatable("audioplayer.item_update_successful"), false);
        } else {
            context.getSource().sendSuccess(() -> Lang.translatable("audioplayer.item_updates_successful", amount), false);
        }
    }

    private static boolean applyToSingleItem(ItemStack stack, PlayerType type, AudioData data, @Nullable String customName) throws CommandSyntaxException {
        checkRange(type.getMaxRange(), data.getRange());
        if (!type.isValid(stack)) {
            return false;
        }
        data.saveToItem(stack, customName);
        return true;
    }

    private static void checkRange(ConfigEntry<Float> maxRange, @Nullable Float range) throws CommandSyntaxException {
        if (range == null) {
            return;
        }
        if (range > maxRange.get()) {
            throw CommandSyntaxException.BUILT_IN_EXCEPTIONS.floatTooHigh().create(range, maxRange.get());
        }
    }

    private interface ApplyFunction<T> {
        boolean apply(ItemStack stack, T t) throws CommandSyntaxException;
    }

}
