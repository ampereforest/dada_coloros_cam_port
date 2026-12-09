.class Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator$1;
.super Ljava/lang/Object;
.source "DadaZoomAnimator.java"

# interfaces
.implements Ljava/lang/Runnable;


# annotations
.annotation system Ldalvik/annotation/EnclosingMethod;
    value = Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->onPreviewZoomRequest(Lcom/oplus/ocs/camera/producer/device/Camera2Impl;FLandroid/os/Handler;)F
.end annotation

.annotation system Ldalvik/annotation/InnerClass;
    accessFlags = 0x0
    name = null
.end annotation


# direct methods
.method constructor <init>()V
    .registers 1

    .line 289
    invoke-direct {p0}, Ljava/lang/Object;-><init>()V

    return-void
.end method


# virtual methods
.method public run()V
    .registers 4

    .line 292
    const/4 v0, 0x0

    invoke-static {v0}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->-$$Nest$sfputsAnimating(Z)V

    .line 293
    const/4 v0, 0x0

    invoke-static {v0}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->-$$Nest$sfputsPendingStep(Ljava/lang/Runnable;)V

    .line 294
    invoke-static {}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->-$$Nest$sfgetsTargetRatio()F

    move-result v0

    invoke-static {v0}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->-$$Nest$smround3(F)F

    move-result v0

    new-instance v1, Ljava/lang/StringBuilder;

    invoke-direct {v1}, Ljava/lang/StringBuilder;-><init>()V

    const-string v2, "done target="

    invoke-virtual {v1, v2}, Ljava/lang/StringBuilder;->append(Ljava/lang/String;)Ljava/lang/StringBuilder;

    move-result-object v1

    invoke-virtual {v1, v0}, Ljava/lang/StringBuilder;->append(F)Ljava/lang/StringBuilder;

    move-result-object v0

    const-string v1, " halSteps=1 [holding-until-resZoom]"

    invoke-virtual {v0, v1}, Ljava/lang/StringBuilder;->append(Ljava/lang/String;)Ljava/lang/StringBuilder;

    move-result-object v0

    invoke-virtual {v0}, Ljava/lang/StringBuilder;->toString()Ljava/lang/String;

    move-result-object v0

    const-string v1, "DadaZoomAnim"

    invoke-static {v1, v0}, Landroid/util/Log;->i(Ljava/lang/String;Ljava/lang/String;)I

    .line 295
    return-void
.end method
