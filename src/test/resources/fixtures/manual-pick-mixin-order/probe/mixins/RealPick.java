package probe.mixins;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(targets="game.Target",priority=REAL_PICK_PRIORITY,remap=false)
public class RealPick {
    @Inject(method="realPick",at=@At("HEAD"),cancellable=true)
    private static void realPick(CallbackInfo callback) {
        if (Boolean.getBoolean("probe.printerCancels")) callback.cancel();
    }
}
