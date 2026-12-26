package me.aleksilassila.litematica.printer.interfaces;

import net.minecraft.world.level.block.*;

public class Implementation {

    /**
     * 可以交互的方块类
     */
    public static Class<?>[] interactiveBlocks = {
            AbstractFurnaceBlock.class,     // 熔炉/烟熏炉/高炉
            CraftingTableBlock.class,       // 工作台
            ChestBlock.class,               // 箱子
            EnderChestBlock.class,          // 末影箱
            ShelfBlock.class,               // 置物架
            DecoratedPotBlock.class,        // 饰纹陶罐
            ChiseledBookShelfBlock.class,   // 雕纹书架
            LeverBlock.class,               // 拉杆
            ButtonBlock.class,              // 按钮
            DoorBlock.class,                // 门
            TrapDoorBlock.class,            // 活板门
            //#if MC >= 260300
            //$$ AbstractBedBlock.class,    // 床和稻草床
            //$$ RedstoneWireBlock.class,   // 红石线
            //#else
            BedBlock.class,                 // 床
            RedStoneWireBlock.class,        // 红石线
            //#endif
            ScaffoldingBlock.class,         // 脚手架
            HopperBlock.class,              // 漏斗
            EnchantingTableBlock.class,     // 附魔台
            NoteBlock.class,                // 音符盒
            JukeboxBlock.class,             // 唱片机
            CakeBlock.class,                // 蛋糕
            CandleCakeBlock.class,          // 插上蜡烛的蛋糕
            FenceGateBlock.class,           // 栅栏门
            BrewingStandBlock.class,        // 酿造台
            AbstractCauldronBlock.class,    // 炼药锅
            ComposterBlock.class,           // 堆肥桶
            RespawnAnchorBlock.class,       // 重生锚
            DaylightDetectorBlock.class,    // 阳光探测器
            CopperGolemStatueBlock.class,   // 铜傀儡雕像
            DragonEggBlock.class,           // 龙蛋
            CommandBlock.class,             // 命令方块
            BeaconBlock.class,              // 信标
            AnvilBlock.class,               // 铁砧
            ComparatorBlock.class,          // 红石比较器
            RepeaterBlock.class,            // 红石中继器
            DropperBlock.class,             // 投掷器
            DispenserBlock.class,           // 发射器
            ShulkerBoxBlock.class,          // 潜影盒
            LecternBlock.class,             // 讲台
            FlowerPotBlock.class,           // 花盆
            BarrelBlock.class,              // 木桶
            BellBlock.class,                // 钟
            SmithingTableBlock.class,       // 锻造台
            LoomBlock.class,                // 织布机
            CartographyTableBlock.class,    // 制图台
            GrindstoneBlock.class,          // 砂轮
            StonecutterBlock.class,         // 切石机
            SmokerBlock.class,              // 烟熏炉
            BlastFurnaceBlock.class,        // 高炉
            CrafterBlock.class,             // 合成器（自动合成台）
            SignBlock.class,                // 告示牌（右键打开编辑界面）
    };

    /**
     * 检查方块是否可以交互
     *
     * @param block 你传入的方块类
     * @return 是否可以交互
     */
    public static boolean isInteractive(Block block) {
        if (block == Blocks.VAULT) {
            return true;
        }
        for (Class<?> clazz : interactiveBlocks) {
            if (clazz.isInstance(block)) {
                return true;
            }
        }
        return false;
    }
}
