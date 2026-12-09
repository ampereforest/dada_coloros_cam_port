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

    .line 202
    invoke-direct {p0}, Ljava/lang/Object;-><init>()V

    return-void
.end method


# virtual methods
.method public run()V
    .registers 7

    .line 205
    invoke-static {}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->-$$Nest$sfgetsAnimating()Z

    move-result v0

    if-eqz v0, :cond_12e

    invoke-static {}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->-$$Nest$sfgetsActiveCam()Lcom/oplus/ocs/camera/producer/device/Camera2Impl;

    move-result-object v0

    if-nez v0, :cond_e

    goto/16 :goto_12e

    .line 208
    :cond_e
    invoke-static {}, Landroid/os/SystemClock;->uptimeMillis()J

    move-result-wide v0

    .line 209
    invoke-static {}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->-$$Nest$sfgetsStartTimeMs()J

    move-result-wide v2

    sub-long v2, v0, v2

    .line 210
    invoke-static {}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->-$$Nest$sfgetsDurationMs()J

    move-result-wide v4

    cmp-long v4, v2, v4

    const/4 v5, 0x1

    if-ltz v4, :cond_7e

    .line 211
    invoke-static {}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->-$$Nest$sfgetsTargetRatio()F

    move-result v0

    .line 212
    invoke-static {}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->-$$Nest$sfgetsActiveCam()Lcom/oplus/ocs/camera/producer/device/Camera2Impl;

    move-result-object v1

    .line 213
    invoke-static {}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->-$$Nest$sfgetsCallbackHandler()Landroid/os/Handler;

    move-result-object v2

    .line 214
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

    .line 215
    :goto_40
    invoke-static {}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->-$$Nest$sfgetsStepCount()I

    move-result v3

    add-int/2addr v3, v5

    .line 216
    invoke-static {v0}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->-$$Nest$sfputsCurrentRatio(F)V

    .line 217
    invoke-static {v0}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->-$$Nest$sfputsLastHalRatio(F)V

    .line 218
    invoke-static {v4}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->-$$Nest$sfputsAnimating(Z)V

    .line 219
    const/4 v4, 0x0

    invoke-static {v4}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->-$$Nest$sfputsPendingStep(Ljava/lang/Runnable;)V

    .line 220
    if-eqz v5, :cond_57

    .line 221
    invoke-virtual {v1, v0, v2}, Lcom/oplus/ocs/camera/producer/device/Camera2Impl;->dadaApplyAnimatedZoom(FLandroid/os/Handler;)Z

    .line 223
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

    .line 224
    return-void

    .line 226
    :cond_7e
    long-to-float v2, v2

    invoke-static {}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->-$$Nest$sfgetsDurationMs()J

    move-result-wide v3

    long-to-float v3, v3

    div-float/2addr v2, v3

    .line 227
    const/4 v3, 0x0

    cmpg-float v4, v2, v3

    if-gez v4, :cond_8b

    move v2, v3

    .line 228
    :cond_8b
    const/high16 v3, 0x3f800000    # 1.0f

    cmpl-float v4, v2, v3

    if-lez v4, :cond_92

    move v2, v3

    .line 229
    :cond_92
    invoke-static {}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->-$$Nest$sfgetsStartRatio()F

    move-result v3

    invoke-static {}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->-$$Nest$sfgetsTargetRatio()F

    move-result v4

    invoke-static {v3, v4, v2}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->-$$Nest$sminterpSmoothLog(FFF)F

    move-result v2

    .line 231
    invoke-static {}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->-$$Nest$sfgetsTargetRatio()F

    move-result v3

    invoke-static {}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->-$$Nest$sfgetsStartRatio()F

    move-result v4

    cmpl-float v3, v3, v4

    if-lez v3, :cond_b7

    invoke-static {}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->-$$Nest$sfgetsLastHalRatio()F

    move-result v3

    cmpg-float v3, v2, v3

    if-gez v3, :cond_b7

    .line 232
    invoke-static {}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->-$$Nest$sfgetsLastHalRatio()F

    move-result v2

    goto :goto_cf

    .line 233
    :cond_b7
    invoke-static {}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->-$$Nest$sfgetsTargetRatio()F

    move-result v3

    invoke-static {}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->-$$Nest$sfgetsStartRatio()F

    move-result v4

    cmpg-float v3, v3, v4

    if-gez v3, :cond_cf

    invoke-static {}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->-$$Nest$sfgetsLastHalRatio()F

    move-result v3

    cmpl-float v3, v2, v3

    if-lez v3, :cond_cf

    .line 234
    invoke-static {}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->-$$Nest$sfgetsLastHalRatio()F

    move-result v2

    .line 236
    :cond_cf
    :goto_cf
    invoke-static {}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->-$$Nest$sfgetsLastHalRatio()F

    move-result v3

    sub-float v3, v2, v3

    invoke-static {v3}, Ljava/lang/Math;->abs(F)F

    move-result v3

    const v4, 0x3c449ba6    # 0.012f

    cmpl-float v3, v3, v4

    if-ltz v3, :cond_100

    .line 237
    invoke-static {v2}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->-$$Nest$sfputsCurrentRatio(F)V

    .line 238
    invoke-static {v2}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->-$$Nest$sfputsLastHalRatio(F)V

    .line 239
    invoke-static {}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->-$$Nest$sfgetsStepCount()I

    move-result v3

    add-int/2addr v3, v5

    invoke-static {v3}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->-$$Nest$sfputsStepCount(I)V

    .line 240
    invoke-static {}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->-$$Nest$sfgetsActiveCam()Lcom/oplus/ocs/camera/producer/device/Camera2Impl;

    move-result-object v3

    invoke-static {}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->-$$Nest$sfgetsCallbackHandler()Landroid/os/Handler;

    move-result-object v4

    invoke-virtual {v3, v2, v4}, Lcom/oplus/ocs/camera/producer/device/Camera2Impl;->dadaApplyAnimatedZoom(FLandroid/os/Handler;)Z

    move-result v2

    if-nez v2, :cond_100

    .line 241
    invoke-static {}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->cancel()V

    .line 242
    return-void

    .line 246
    :cond_100
    invoke-static {}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->-$$Nest$sfgetsAnimHandler()Landroid/os/Handler;

    move-result-object v2

    if-eqz v2, :cond_12d

    invoke-static {}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->-$$Nest$sfgetsAnimating()Z

    move-result v2

    if-eqz v2, :cond_12d

    .line 247
    invoke-static {}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->-$$Nest$sfgetsNextTickMs()J

    move-result-wide v2

    const-wide/16 v4, 0x10

    add-long/2addr v2, v4

    invoke-static {v2, v3}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->-$$Nest$sfputsNextTickMs(J)V

    .line 248
    invoke-static {}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->-$$Nest$sfgetsNextTickMs()J

    move-result-wide v2

    cmp-long v2, v2, v0

    if-gtz v2, :cond_122

    .line 249
    add-long/2addr v0, v4

    invoke-static {v0, v1}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->-$$Nest$sfputsNextTickMs(J)V

    .line 251
    :cond_122
    invoke-static {}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->-$$Nest$sfgetsAnimHandler()Landroid/os/Handler;

    move-result-object v0

    invoke-static {}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->-$$Nest$sfgetsNextTickMs()J

    move-result-wide v1

    invoke-virtual {v0, p0, v1, v2}, Landroid/os/Handler;->postAtTime(Ljava/lang/Runnable;J)Z

    .line 253
    :cond_12d
    return-void

    .line 206
    :cond_12e
    :goto_12e
    return-void
.end method
