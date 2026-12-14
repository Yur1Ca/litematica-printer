package me.aleksilassila.litematica.printer.handler.handlers.bedrock;

import me.aleksilassila.litematica.printer.printer.PrinterBox;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Blocks;

import java.util.ArrayList;
import java.util.List;
import java.util.function.LongSupplier;
import java.util.function.Predicate;

/** Cached machine plan for one bedrock candidate and its local world revision. */
record BedrockCandidatePlan(
        BlockPos pos,
        BedrockMachineLayout layout,
        BedrockTorchPlacement placement,
        BlockPos slimePos,
        List<BlockPos> structuralPositions,
        List<BlockPos> powerReservationPositions,
        PrinterBox footprint,
        long planRevision
) {
    static BedrockCandidatePlan build(ClientLevel level, BlockPos pos, LongSupplier revision) {
        BedrockMachineLayout layout = BedrockMachineLayout.find(level, pos);
        PlacementSelection placementSelection = layout == null ? null : findPlacementSelection(level, layout, pos, p -> true);
        BedrockTorchPlacement placement = placementSelection == null ? null : placementSelection.placement();
        BlockPos slimePos = placementSelection == null ? null : placementSelection.slimePos();
        return new BedrockCandidatePlan(
                pos,
                layout,
                placement,
                slimePos,
                buildStructuralPositions(pos, layout),
                buildPowerReservationPositions(placement),
                footprint(pos),
                revision.getAsLong()
        );
    }

    BedrockCandidatePlan withRevision(long revision) {
        if (this.planRevision == revision) return this;
        return new BedrockCandidatePlan(
                this.pos,
                this.layout,
                this.placement,
                this.slimePos,
                this.structuralPositions,
                this.powerReservationPositions,
                this.footprint,
                revision
        );
    }

    private static PrinterBox footprint(BlockPos pos) {
        // Layout search reaches at most three blocks from the bedrock target. One extra block
        // covers neighbor-dependent support and torch-face changes at the boundary.
        return new PrinterBox(
                pos.getX() - 4,
                pos.getY() - 4,
                pos.getZ() - 4,
                pos.getX() + 4,
                pos.getY() + 4,
                pos.getZ() + 4
        );
    }

    private static List<BlockPos> buildStructuralPositions(BlockPos bedrockPos, BedrockMachineLayout layout) {
        List<BlockPos> positions = new ArrayList<>(3);
        positions.add(bedrockPos);
        if (layout != null) {
            positions.add(layout.getPistonPos());
            positions.add(layout.getHeadPos());
        }
        return positions;
    }

    private static List<BlockPos> buildPowerReservationPositions(BedrockTorchPlacement placement) {
        if (placement == null) {
            return List.of();
        }
        List<BlockPos> positions = new ArrayList<>(2);
        if (placement.getSupportPos() != null) {
            positions.add(placement.getSupportPos());
        }
        if (placement.getTorchPos() != null) {
            positions.add(placement.getTorchPos());
        }
        return positions;
    }

    /** A one-pass handoff. Keep the cached default independent of transient reservations. */
    BedrockCandidatePlan alternate(ClientLevel level, Predicate<BedrockTorchPlacement> allowed) {
        var choice = findPlacementSelection(level, layout, pos, allowed);
        if (choice == null) return null;
        return new BedrockCandidatePlan(pos, layout, choice.placement(), choice.slimePos(), structuralPositions,
                buildPowerReservationPositions(choice.placement()), footprint, planRevision);
    }

    private static PlacementSelection findPlacementSelection(ClientLevel level, BedrockMachineLayout layout,
                                                              BlockPos bedrockPos, Predicate<BedrockTorchPlacement> allowed) {
        BedrockTorchPlacement placement = BedrockEnvironment.findTorchPlacement(
                level,
                layout.getPistonPos(),
                layout.getPistonOffset().getOpposite(),
                allowed,
                bedrockPos,
                layout.getPistonPos(),
                layout.getHeadPos()
        );
        if (placement != null) {
            return new PlacementSelection(placement, level.getBlockState(placement.getSupportPos()).is(Blocks.SLIME_BLOCK)
                    ? placement.getSupportPos()
                    : null);
        }
        placement = BedrockEnvironment.findPossibleSlimeTorchPlacement(
                level,
                layout.getPistonPos(),
                layout.getPistonOffset().getOpposite(),
                allowed,
                bedrockPos,
                layout.getPistonPos(),
                layout.getHeadPos()
        );
        return placement == null ? null : new PlacementSelection(placement, placement.getSupportPos());
    }

    private record PlacementSelection(BedrockTorchPlacement placement, BlockPos slimePos) { }
}
