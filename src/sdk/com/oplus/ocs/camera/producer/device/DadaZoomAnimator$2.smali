.class Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator$2;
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

    .line 316
    invoke-direct {p0}, Ljava/lang/Object;-><init>()V

    return-void
.end method


# virtual methods
.method public run()V
    .registers 8

    .line 319
    invoke-static {}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->-$$Nest$sfgetsAnimating()Z

    move-result v0

    if-eqz v0, :cond_12e

    invoke-static {}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->-$$Nest$sfgetsActiveCam()Lcom/oplus/ocs/camera/producer/device/Camera2Impl;

    move-result-object v0

    if-nez v0, :cond_e

    goto/16 :goto_12e

    .line 322
    :cond_e
    invoke-static {}, Landroid/os/SystemClock;->uptimeMillis()J

    move-result-wide v0

    .line 323
    invoke-static {}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->-$$Nest$sfgetsStartTimeMs()J

    move-result-wide v2

    sub-long v2, v0, v2

    .line 324
    invoke-static {}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->-$$Nest$sfgetsDurationMs()J

    move-result-wide v4

    cmp-long v4, v2, v4

    const/4 v5, 0x1

    if-ltz v4, :cond_7e

    .line 325
    invoke-static {}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->-$$Nest$sfgetsTargetRatio()F

    move-result v0

    .line 326
    invoke-static {}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->-$$Nest$sfgetsActiveCam()Lcom/oplus/ocs/camera/producer/device/Camera2Impl;

    move-result-object v1

    .line 327
    invoke-static {}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->-$$Nest$sfgetsCallbackHandler()Landroid/os/Handler;

    move-result-object v2

    .line 328
    invoke-static {}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->-$$Nest$sfgetsLastHalRatio()F

    move-result v3

    sub-float/2addr v3, v0

    invoke-static {v3}, Ljava/lang/Math;->abs(F)F

    move-result v3

    const v4, 0x3b03126f    # 0.002f

    cmpl-float v3, v3, v4

    const/4 v4, 0x0

    if-lez v3, :cond_3f

    goto :goto_40

    :cond_3f
    move v5, v4

    .line 329
    :goto_40
    invoke-static {}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->-$$Nest$sfgetsStepCount()I

    move-result v3

    add-int/2addr v3, v5

    .line 330
    invoke-static {v0}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->-$$Nest$sfputsCurrentRatio(F)V

    .line 331
    invoke-static {v0}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->-$$Nest$sfputsLastHalRatio(F)V

    .line 332
    invoke-static {v4}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->-$$Nest$sfputsAnimating(Z)V

    .line 333
    const/4 v4, 0x0

    invoke-static {v4}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->-$$Nest$sfputsPendingStep(Ljava/lang/Runnable;)V

    .line 334
    if-eqz v5, :cond_57

    .line 335
    invoke-virtual {v1, v0, v2}, Lcom/oplus/ocs/camera/producer/device/Camera2Impl;->dadaApplyAnimatedZoom(FLandroid/os/Handler;)Z

    .line 337
    :cond_57
    invoke-static {v0}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->-$$Nest$smround3(F)F

    move-result v0

    new-instance v1, Ljava/lang/StringBuilder;

    invoke-direct {v1}, Ljava/lang/StringBuilder;-><init>()V

    const-string v2, "done target="

    invoke-virtual {v1, v2}, Ljava/lang/StringBuilder;->append(Ljava/lang/String;)Ljava/lang/StringBuilder;

    move-result-object v1

    invoke-virtual {v1, v0}, Ljava/lang/StringBuilder;->append(F)Ljava/lang/StringBuilder;

    move-result-object v0

    const-string v1, " halSteps="

    invoke-virtual {v0, v1}, Ljava/lang/StringBuilder;->append(Ljava/lang/String;)Ljava/lang/StringBuilder;

    move-result-object v0

    invoke-virtual {v0, v3}, Ljava/lang/StringBuilder;->append(I)Ljava/lang/StringBuilder;

    move-result-object v0

    invoke-virtual {v0}, Ljava/lang/StringBuilder;->toString()Ljava/lang/String;

    move-result-object v0

    const-string v1, "DadaZoomAnim"

    invoke-static {v1, v0}, Landroid/util/Log;->i(Ljava/lang/String;Ljava/lang/String;)I

    .line 338
    return-void

    .line 340
    :cond_7e
    long-to-float v2, v2

    invoke-static {}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->-$$Nest$sfgetsDurationMs()J

    move-result-wide v3

    long-to-float v3, v3

    div-float/2addr v2, v3

    .line 341
    const/4 v3, 0x0

    cmpg-float v4, v2, v3

    if-gez v4, :cond_8b

    move v2, v3

    .line 342
    :cond_8b
    const/high16 v3, 0x3f800000    # 1.0f

    cmpl-float v4, v2, v3

    if-lez v4, :cond_92

    move v2, v3

    .line 343
    :cond_92
    invoke-static {}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->-$$Nest$sfgetsStartRatio()F

    move-result v4

    invoke-static {}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->-$$Nest$sfgetsTargetRatio()F

    move-result v6

    invoke-static {v4, v6, v2}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->-$$Nest$sminterpSmoothLog(FFF)F

    move-result v4

    .line 344
    invoke-static {v4}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->-$$Nest$sfputsCurrentRatio(F)V

    .line 346
    invoke-static {}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->-$$Nest$sfgetsTargetRatio()F

    move-result v4

    invoke-static {}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->-$$Nest$sfgetsStartRatio()F

    move-result v6

    cmpg-float v4, v4, v6

    if-gez v4, :cond_ba

    .line 347
    const v4, 0x3fc66666    # 1.55f

    mul-float/2addr v2, v4

    const v4, 0x3eb33333    # 0.35f

    add-float/2addr v2, v4

    invoke-static {v3, v2}, Ljava/lang/Math;->min(FF)F

    move-result v2

    goto :goto_c6

    .line 348
    :cond_ba
    const v4, 0x3f8ccccd    # 1.1f

    mul-float/2addr v2, v4

    const v4, 0x3dcccccd    # 0.1f

    add-float/2addr v2, v4

    invoke-static {v3, v2}, Ljava/lang/Math;->min(FF)F

    move-result v2

    .line 349
    :goto_c6
    invoke-static {}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->-$$Nest$sfgetsStartRatio()F

    move-result v3

    invoke-static {}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->-$$Nest$sfgetsTargetRatio()F

    move-result v4

    invoke-static {v3, v4, v2}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->-$$Nest$sminterpSmoothLog(FFF)F

    move-result v2

    .line 350
    invoke-static {}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->-$$Nest$sfgetsLastHalRatio()F

    move-result v3

    sub-float v3, v2, v3

    invoke-static {v3}, Ljava/lang/Math;->abs(F)F

    move-result v3

    const v4, 0x3c449ba6    # 0.012f

    cmpl-float v3, v3, v4

    if-ltz v3, :cond_100

    .line 351
    invoke-static {v2}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->-$$Nest$sfputsLastHalRatio(F)V

    .line 352
    invoke-static {}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->-$$Nest$sfgetsStepCount()I

    move-result v3

    add-int/2addr v3, v5

    invoke-static {v3}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->-$$Nest$sfputsStepCount(I)V

    .line 353
    invoke-static {}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->-$$Nest$sfgetsActiveCam()Lcom/oplus/ocs/camera/producer/device/Camera2Impl;

    move-result-object v3

    invoke-static {}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->-$$Nest$sfgetsCallbackHandler()Landroid/os/Handler;

    move-result-object v4

    invoke-virtual {v3, v2, v4}, Lcom/oplus/ocs/camera/producer/device/Camera2Impl;->dadaApplyAnimatedZoom(FLandroid/os/Handler;)Z

    move-result v2

    if-nez v2, :cond_100

    .line 354
    invoke-static {}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->cancel()V

    .line 355
    return-void

    .line 359
    :cond_100
    invoke-static {}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->-$$Nest$sfgetsAnimHandler()Landroid/os/Handler;

    move-result-object v2

    if-eqz v2, :cond_12d

    invoke-static {}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->-$$Nest$sfgetsAnimating()Z

    move-result v2

    if-eqz v2, :cond_12d

    .line 360
    invoke-static {}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->-$$Nest$sfgetsNextTickMs()J

    move-result-wide v2

    const-wide/16 v4, 0x10

    add-long/2addr v2, v4

    invoke-static {v2, v3}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->-$$Nest$sfputsNextTickMs(J)V

    .line 361
    invoke-static {}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->-$$Nest$sfgetsNextTickMs()J

    move-result-wide v2

    cmp-long v2, v2, v0

    if-gtz v2, :cond_122

    .line 362
    add-long/2addr v0, v4

    invoke-static {v0, v1}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->-$$Nest$sfputsNextTickMs(J)V

    .line 364
    :cond_122
    invoke-static {}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->-$$Nest$sfgetsAnimHandler()Landroid/os/Handler;

    move-result-object v0

    invoke-static {}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->-$$Nest$sfgetsNextTickMs()J

    move-result-wide v1

    invoke-virtual {v0, p0, v1, v2}, Landroid/os/Handler;->postAtTime(Ljava/lang/Runnable;J)Z

    .line 366
    :cond_12d
    return-void

    .line 320
    :cond_12e
    :goto_12e
    return-void
.end method
