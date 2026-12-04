package me.aleksilassila.litematica.printer.guide.guides;

import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.enums.BlockMatchResult;
import me.aleksilassila.litematica.printer.guide.Guide;
import me.aleksilassila.litematica.printer.guide.Result;
import me.aleksilassila.litematica.printer.printer.SchematicBlockContext;
import me.aleksilassila.litematica.printer.printer.action.Action;
import me.aleksilassila.litematica.printer.utils.minecraft.BlockUtils;
import me.aleksilassila.litematica.printer.utils.minecraft.IdentifierUtils;
import net.minecraft.core.Direction;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.block.BaseCoralPlantTypeBlock;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;

import java.util.ArrayList;
import java.util.List;

/**
 * 死珊瑚
 */
public class CoralGuide extends Guide {

    private final Identifier blockId;

    public CoralGuide(SchematicBlockContext context) {
        super(context);
        this.blockId = BlockUtils.getKey(requiredBlock);
    }

    @Override
    protected boolean canExecute() {
        return blockId.toString().contains("coral");
    }

    @Override
    protected Result onBuildActionMissingBlock(BlockMatchResult state) {
        // Wet targets bypass the common survival check. A fan would fall back to another face.
        if (requiredBlock instanceof BaseCoralPlantTypeBlock && isWaterBlock(requiredState)
                && !requiredState.canSurvive(level, blockPos)) return Result.SKIP;
        List<Item> items = new ArrayList<>();
        items.add(requiredBlock.asItem());

        if (Configs.Print.REPLACE_CORAL.getBooleanValue()) {
            Identifier coralId = IdentifierUtils.of(blockId.toString().replace("dead_", ""));
            if (!blockId.equals(coralId)) {
                items.add(BlockUtils.getBlock(coralId).asItem());
            }
        }

        Action action = new Action();
        action.setItems(items.toArray(new Item[0]));

        if (!blockId.getPath().contains("_block")) {
            if (requiredState.hasProperty(BlockStateProperties.HORIZONTAL_FACING)) {
                action.setSides(requiredState.getValue(BlockStateProperties.HORIZONTAL_FACING).getOpposite());
            } else if (requiredBlock instanceof BaseCoralPlantTypeBlock) {
                action.setSides(Direction.DOWN);
            }
            action.setRequiresSupport();
        }

        return Result.success(action);
    }
}
