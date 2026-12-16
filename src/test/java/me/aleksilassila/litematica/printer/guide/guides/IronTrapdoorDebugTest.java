package me.aleksilassila.litematica.printer.guide.guides;

import me.aleksilassila.litematica.printer.printer.action.IronTrapdoorDebugAction;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.Half;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class IronTrapdoorDebugTest {
    @BeforeAll
    static void bootstrapMinecraft() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        //#if MC >= 260100
        net.minecraft.core.registries.BuiltInRegistries.DATA_COMPONENT_INITIALIZERS
                //#if MC >= 260300
                //$$ .build(net.minecraft.data.registries.VanillaRegistries.createWorldLookup()).forEach(p -> p.apply());
                //#else
                .build(net.minecraft.data.registries.VanillaRegistries.createLookup()).forEach(p -> p.apply());
                //#endif
        //#endif
    }

    @Test
    void debugStickOnlyTargetsIronTrapdoorAndAllowedProperties() {
        var current = Blocks.IRON_TRAPDOOR.defaultBlockState();
        assertSame(TrapDoorBlock.FACING, IronTrapdoorDebugAction.nextProperty(
                current.setValue(TrapDoorBlock.FACING, current.getValue(TrapDoorBlock.FACING).getOpposite()), current));
        assertSame(TrapDoorBlock.HALF, IronTrapdoorDebugAction.nextProperty(
                current.setValue(TrapDoorBlock.HALF, Half.TOP), current.setValue(TrapDoorBlock.HALF, Half.BOTTOM)));
        assertSame(BlockStateProperties.OPEN, IronTrapdoorDebugAction.nextProperty(
                current.setValue(BlockStateProperties.OPEN, true), current.setValue(BlockStateProperties.OPEN, false)));
        assertNull(IronTrapdoorDebugAction.nextProperty(Blocks.OAK_TRAPDOOR.defaultBlockState(), current));
        assertNull(IronTrapdoorDebugAction.nextProperty(current.setValue(BlockStateProperties.WATERLOGGED, true), current));
        assertNull(IronTrapdoorDebugAction.nextProperty(current.setValue(BlockStateProperties.POWERED, true), current));
    }

    @Test
    void detachedPlayerCannotAcquireOrUseDebugStick() {
        var setting = me.aleksilassila.litematica.printer.config.Configs.Print.PRINT_IRON_TRAPDOOR_DEBUG_STICK;
        boolean old = setting.getBooleanValue();
        try {
            setting.setBooleanValue(true);
            assertFalse(IronTrapdoorDebugAction.allowed(null));
            setting.setBooleanValue(false);
            assertFalse(IronTrapdoorDebugAction.allowed(null));
        } finally {
            setting.setBooleanValue(old);
        }
    }

    @Test
    void selectedPropertyMustMatchTheHeldDebugStick() {
        var stick = IronTrapdoorDebugAction.stackFor(BlockStateProperties.OPEN);
        assertTrue(IronTrapdoorDebugAction.selects(stick, BlockStateProperties.OPEN));
        assertFalse(IronTrapdoorDebugAction.selects(stick, TrapDoorBlock.HALF));
        assertFalse(IronTrapdoorDebugAction.selects(new ItemStack(Items.STICK), BlockStateProperties.OPEN));
        assertThrows(IllegalArgumentException.class, () -> IronTrapdoorDebugAction.stackFor(BlockStateProperties.POWERED));
    }

}
