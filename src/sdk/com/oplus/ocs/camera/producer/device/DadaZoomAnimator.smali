.class public final Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;
.super Ljava/lang/Object;
.source "DadaZoomAnimator.java"


# static fields
.field private static final FRAME_MS:J = 0x10L

.field private static final TAG:Ljava/lang/String; = "DadaZoomAnim"

.field private static final ZOOM_IN_HOLD_MAX_MS:J = 0x352L

.field private static final ZOOM_OUT_WAIT_MAX_MS:J = 0x3b6L

.field private static sActiveCam:Lcom/oplus/ocs/camera/producer/device/Camera2Impl;

.field private static sAnimHandler:Landroid/os/Handler;

.field private static volatile sAnimating:Z

.field private static sCallbackHandler:Landroid/os/Handler;

.field private static volatile sCurrentRatio:F

.field private static volatile sDurationMs:J

.field private static volatile sHoldUntilMs:J

.field private static volatile sLastHalRatio:F

.field private static sLastRequestMs:J

.field private static sNextTickMs:J

.field private static sPendingStep:Ljava/lang/Runnable;

.field private static volatile sPendingUncrop:Z

.field private static volatile sStartRatio:F

.field private static volatile sStartTimeMs:J

.field private static sStepCount:I

.field private static volatile sTargetRatio:F

.field private static volatile sUncropArmedMs:J

.field private static volatile sUncropDurMs:J

.field private static volatile sUncropFrom:F

.field private static volatile sUncropStartMs:J

.field private static volatile sUncropTarget:F

.field private static volatile sZoomInHold:Z


# direct methods
.method static bridge synthetic -$$Nest$sfgetsActiveCam()Lcom/oplus/ocs/camera/producer/device/Camera2Impl;
    .registers 1

    sget-object v0, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sActiveCam:Lcom/oplus/ocs/camera/producer/device/Camera2Impl;

    return-object v0
.end method

.method static bridge synthetic -$$Nest$sfgetsAnimHandler()Landroid/os/Handler;
    .registers 1

    sget-object v0, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sAnimHandler:Landroid/os/Handler;

    return-object v0
.end method

.method static bridge synthetic -$$Nest$sfgetsAnimating()Z
    .registers 1

    sget-boolean v0, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sAnimating:Z

    return v0
.end method

.method static bridge synthetic -$$Nest$sfgetsCallbackHandler()Landroid/os/Handler;
    .registers 1

    sget-object v0, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sCallbackHandler:Landroid/os/Handler;

    return-object v0
.end method

.method static bridge synthetic -$$Nest$sfgetsDurationMs()J
    .registers 2

    sget-wide v0, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sDurationMs:J

    return-wide v0
.end method

.method static bridge synthetic -$$Nest$sfgetsLastHalRatio()F
    .registers 1

    sget v0, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sLastHalRatio:F

    return v0
.end method

.method static bridge synthetic -$$Nest$sfgetsNextTickMs()J
    .registers 2

    sget-wide v0, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sNextTickMs:J

    return-wide v0
.end method

.method static bridge synthetic -$$Nest$sfgetsStartRatio()F
    .registers 1

    sget v0, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sStartRatio:F

    return v0
.end method

.method static bridge synthetic -$$Nest$sfgetsStartTimeMs()J
    .registers 2

    sget-wide v0, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sStartTimeMs:J

    return-wide v0
.end method

.method static bridge synthetic -$$Nest$sfgetsStepCount()I
    .registers 1

    sget v0, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sStepCount:I

    return v0
.end method

.method static bridge synthetic -$$Nest$sfgetsTargetRatio()F
    .registers 1

    sget v0, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sTargetRatio:F

    return v0
.end method

.method static bridge synthetic -$$Nest$sfputsAnimating(Z)V
    .registers 1

    sput-boolean p0, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sAnimating:Z

    return-void
.end method

.method static bridge synthetic -$$Nest$sfputsCurrentRatio(F)V
    .registers 1

    sput p0, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sCurrentRatio:F

    return-void
.end method

.method static bridge synthetic -$$Nest$sfputsLastHalRatio(F)V
    .registers 1

    sput p0, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sLastHalRatio:F

    return-void
.end method

.method static bridge synthetic -$$Nest$sfputsNextTickMs(J)V
    .registers 2

    sput-wide p0, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sNextTickMs:J

    return-void
.end method

.method static bridge synthetic -$$Nest$sfputsPendingStep(Ljava/lang/Runnable;)V
    .registers 1

    sput-object p0, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sPendingStep:Ljava/lang/Runnable;

    return-void
.end method

.method static bridge synthetic -$$Nest$sfputsStepCount(I)V
    .registers 1

    sput p0, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sStepCount:I

    return-void
.end method

.method static bridge synthetic -$$Nest$sminterpSmoothLog(FFF)F
    .registers 3

    invoke-static {p0, p1, p2}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->interpSmoothLog(FFF)F

    move-result p0

    return p0
.end method

.method static bridge synthetic -$$Nest$smround3(F)F
    .registers 1

    invoke-static {p0}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->round3(F)F

    move-result p0

    return p0
.end method

.method static constructor <clinit>()V
    .registers 6

    .line 29
    const/4 v0, 0x0

    sput-boolean v0, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sAnimating:Z

    .line 30
    sput-boolean v0, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sZoomInHold:Z

    .line 31
    sput-boolean v0, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sPendingUncrop:Z

    .line 33
    const/high16 v1, 0x3f800000    # 1.0f

    sput v1, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sStartRatio:F

    .line 34
    sput v1, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sCurrentRatio:F

    .line 35
    sput v1, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sTargetRatio:F

    .line 36
    sput v1, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sLastHalRatio:F

    .line 37
    const-wide/16 v2, 0x0

    sput-wide v2, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sStartTimeMs:J

    .line 38
    const-wide/16 v4, 0xc3

    sput-wide v4, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sDurationMs:J

    .line 39
    sput-wide v2, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sHoldUntilMs:J

    .line 42
    sput v1, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sUncropFrom:F

    .line 43
    sput v1, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sUncropTarget:F

    .line 44
    sput-wide v2, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sUncropArmedMs:J

    .line 45
    sput-wide v2, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sUncropStartMs:J

    .line 46
    sput-wide v4, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sUncropDurMs:J

    .line 48
    sput-wide v2, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sNextTickMs:J

    .line 49
    sput-wide v2, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sLastRequestMs:J

    .line 50
    const/4 v1, 0x0

    sput-object v1, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sActiveCam:Lcom/oplus/ocs/camera/producer/device/Camera2Impl;

    .line 51
    sput-object v1, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sCallbackHandler:Landroid/os/Handler;

    .line 52
    sput v0, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sStepCount:I

    return-void
.end method

.method private constructor <init>()V
    .registers 1

    .line 54
    invoke-direct {p0}, Ljava/lang/Object;-><init>()V

    return-void
.end method

.method public static cancel()V
    .registers 3

    .line 143
    sget-object v0, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sAnimHandler:Landroid/os/Handler;

    if-eqz v0, :cond_f

    sget-object v0, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sPendingStep:Ljava/lang/Runnable;

    if-eqz v0, :cond_f

    .line 144
    sget-object v0, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sAnimHandler:Landroid/os/Handler;

    sget-object v1, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sPendingStep:Ljava/lang/Runnable;

    invoke-virtual {v0, v1}, Landroid/os/Handler;->removeCallbacks(Ljava/lang/Runnable;)V

    .line 146
    :cond_f
    const/4 v0, 0x0

    sput-object v0, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sPendingStep:Ljava/lang/Runnable;

    .line 147
    const/4 v1, 0x0

    sput-boolean v1, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sAnimating:Z

    .line 148
    sput-boolean v1, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sZoomInHold:Z

    .line 149
    sput-boolean v1, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sPendingUncrop:Z

    .line 150
    const-wide/16 v1, 0x0

    sput-wide v1, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sUncropStartMs:J

    .line 151
    sput-object v0, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sActiveCam:Lcom/oplus/ocs/camera/producer/device/Camera2Impl;

    .line 152
    sput-object v0, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sCallbackHandler:Landroid/os/Handler;

    .line 153
    return-void
.end method

.method private static clampZoom(F)F
    .registers 3

    .line 374
    const v0, 0x3f19999a    # 0.6f

    cmpg-float v1, p0, v0

    if-gez v1, :cond_8

    return v0

    .line 375
    :cond_8
    const/high16 v0, 0x41200000    # 10.0f

    cmpl-float v1, p0, v0

    if-lez v1, :cond_f

    return v0

    .line 376
    :cond_f
    return p0
.end method

.method public static getDisplayZoomRatio()F
    .registers 1

    .line 81
    const/high16 v0, -0x40800000    # -1.0f

    invoke-static {v0}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->getDisplayZoomRatioForRes(F)F

    move-result v0

    return v0
.end method

.method public static getDisplayZoomRatioForRes(F)F
    .registers 12

    .line 89
    invoke-static {}, Landroid/os/SystemClock;->uptimeMillis()J

    move-result-wide v0

    .line 91
    sget-boolean v2, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sPendingUncrop:Z

    const/high16 v3, 0x3f000000    # 0.5f

    const/4 v4, 0x0

    const-wide/16 v5, 0x0

    if-eqz v2, :cond_a6

    .line 92
    sget v2, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sUncropFrom:F

    .line 93
    sget v7, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sUncropTarget:F

    .line 94
    sget-wide v8, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sUncropStartMs:J

    .line 95
    cmp-long v10, v8, v5

    if-nez v10, :cond_8f

    .line 96
    sget-wide v5, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sUncropArmedMs:J

    sub-long v5, v0, v5

    const-wide/16 v8, 0x3b6

    cmp-long v5, v5, v8

    if-lez v5, :cond_24

    .line 97
    sput-boolean v4, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sPendingUncrop:Z

    .line 98
    return v7

    .line 101
    :cond_24
    cmpl-float v3, p0, v3

    if-lez v3, :cond_8a

    const v4, 0x3f747ae1    # 0.955f

    mul-float/2addr v4, v2

    cmpg-float v4, p0, v4

    if-gez v4, :cond_8a

    .line 102
    sput-wide v0, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sUncropStartMs:J

    .line 103
    invoke-static {p0}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->round3(F)F

    move-result p0

    invoke-static {v2}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->round3(F)F

    move-result v3

    .line 104
    invoke-static {v7}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->round3(F)F

    move-result v4

    sget-wide v5, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sUncropDurMs:J

    sget-wide v7, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sUncropArmedMs:J

    sub-long/2addr v0, v7

    new-instance v7, Ljava/lang/StringBuilder;

    invoke-direct {v7}, Ljava/lang/StringBuilder;-><init>()V

    const-string v8, "uncrop latch: resZoom="

    invoke-virtual {v7, v8}, Ljava/lang/StringBuilder;->append(Ljava/lang/String;)Ljava/lang/StringBuilder;

    move-result-object v7

    invoke-virtual {v7, p0}, Ljava/lang/StringBuilder;->append(F)Ljava/lang/StringBuilder;

    move-result-object p0

    const-string v7, " easing "

    invoke-virtual {p0, v7}, Ljava/lang/StringBuilder;->append(Ljava/lang/String;)Ljava/lang/StringBuilder;

    move-result-object p0

    invoke-virtual {p0, v3}, Ljava/lang/StringBuilder;->append(F)Ljava/lang/StringBuilder;

    move-result-object p0

    const-string v3, " -> "

    invoke-virtual {p0, v3}, Ljava/lang/StringBuilder;->append(Ljava/lang/String;)Ljava/lang/StringBuilder;

    move-result-object p0

    invoke-virtual {p0, v4}, Ljava/lang/StringBuilder;->append(F)Ljava/lang/StringBuilder;

    move-result-object p0

    const-string v3, " over "

    invoke-virtual {p0, v3}, Ljava/lang/StringBuilder;->append(Ljava/lang/String;)Ljava/lang/StringBuilder;

    move-result-object p0

    invoke-virtual {p0, v5, v6}, Ljava/lang/StringBuilder;->append(J)Ljava/lang/StringBuilder;

    move-result-object p0

    const-string v3, "ms (wait="

    invoke-virtual {p0, v3}, Ljava/lang/StringBuilder;->append(Ljava/lang/String;)Ljava/lang/StringBuilder;

    move-result-object p0

    invoke-virtual {p0, v0, v1}, Ljava/lang/StringBuilder;->append(J)Ljava/lang/StringBuilder;

    move-result-object p0

    const-string v0, "ms)"

    invoke-virtual {p0, v0}, Ljava/lang/StringBuilder;->append(Ljava/lang/String;)Ljava/lang/StringBuilder;

    move-result-object p0

    invoke-virtual {p0}, Ljava/lang/StringBuilder;->toString()Ljava/lang/String;

    move-result-object p0

    .line 103
    const-string v0, "DadaZoomAnim"

    invoke-static {v0, p0}, Landroid/util/Log;->i(Ljava/lang/String;Ljava/lang/String;)I

    .line 106
    return v2

    .line 108
    :cond_8a
    if-lez v3, :cond_8d

    goto :goto_8e

    :cond_8d
    move p0, v2

    :goto_8e
    return p0

    .line 110
    :cond_8f
    sub-long/2addr v0, v8

    .line 111
    sget-wide v8, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sUncropDurMs:J

    .line 112
    cmp-long p0, v8, v5

    if-lez p0, :cond_a3

    cmp-long p0, v0, v8

    if-ltz p0, :cond_9b

    goto :goto_a3

    .line 116
    :cond_9b
    long-to-float p0, v0

    long-to-float v0, v8

    div-float/2addr p0, v0

    .line 117
    invoke-static {v2, v7, p0}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->interpSmoothLog(FFF)F

    move-result p0

    return p0

    .line 113
    :cond_a3
    :goto_a3
    sput-boolean v4, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sPendingUncrop:Z

    .line 114
    return v7

    .line 120
    :cond_a6
    sget-boolean v2, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sAnimating:Z

    if-eqz v2, :cond_d0

    .line 121
    sget-wide v2, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sDurationMs:J

    .line 122
    cmp-long p0, v2, v5

    if-gtz p0, :cond_b3

    sget p0, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sTargetRatio:F

    return p0

    .line 123
    :cond_b3
    sget-wide v7, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sStartTimeMs:J

    sub-long/2addr v0, v7

    .line 124
    cmp-long p0, v0, v5

    if-gtz p0, :cond_bd

    sget p0, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sStartRatio:F

    return p0

    .line 125
    :cond_bd
    cmp-long p0, v0, v2

    if-ltz p0, :cond_c4

    sget p0, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sTargetRatio:F

    return p0

    .line 126
    :cond_c4
    long-to-float p0, v0

    long-to-float v0, v2

    div-float/2addr p0, v0

    .line 127
    sget v0, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sStartRatio:F

    sget v1, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sTargetRatio:F

    invoke-static {v0, v1, p0}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->interpSmoothLog(FFF)F

    move-result p0

    return p0

    .line 130
    :cond_d0
    sget-boolean v2, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sZoomInHold:Z

    if-eqz v2, :cond_ed

    .line 131
    sget v2, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sTargetRatio:F

    .line 132
    sget-wide v5, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sHoldUntilMs:J

    cmp-long v0, v0, v5

    if-gtz v0, :cond_ea

    cmpl-float v0, p0, v3

    if-lez v0, :cond_e9

    const v0, 0x3f79999a    # 0.975f

    mul-float/2addr v0, v2

    cmpl-float p0, p0, v0

    if-ltz p0, :cond_e9

    goto :goto_ea

    .line 136
    :cond_e9
    return v2

    .line 133
    :cond_ea
    :goto_ea
    sput-boolean v4, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sZoomInHold:Z

    .line 134
    return v2

    .line 139
    :cond_ed
    sget p0, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sTargetRatio:F

    return p0
.end method

.method private static interpSmoothLog(FFF)F
    .registers 11

    .line 380
    float-to-double v0, p2

    .line 381
    const-wide/high16 v2, 0x3ff0000000000000L    # 1.0

    sub-double v4, v2, v0

    .line 382
    mul-double v6, v4, v4

    mul-double/2addr v6, v4

    sub-double v4, v2, v6

    .line 383
    const-wide v6, 0x400921fb54442d18L    # Math.PI

    mul-double/2addr v0, v6

    invoke-static {v0, v1}, Ljava/lang/Math;->cos(D)D

    move-result-wide v0

    sub-double/2addr v2, v0

    const-wide/high16 v0, 0x3fe0000000000000L    # 0.5

    mul-double/2addr v2, v0

    .line 384
    const-wide v0, 0x3fe70a3d70a3d70aL    # 0.72

    mul-double/2addr v4, v0

    const-wide v0, 0x3fd1eb851eb851ecL    # 0.28

    mul-double/2addr v2, v0

    add-double/2addr v4, v2

    .line 385
    float-to-double v0, p0

    float-to-double p0, p1

    div-double/2addr p0, v0

    invoke-static {p0, p1, v4, v5}, Ljava/lang/Math;->pow(DD)D

    move-result-wide p0

    mul-double/2addr v0, p0

    .line 386
    double-to-float p0, v0

    invoke-static {p0}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->clampZoom(F)F

    move-result p0

    return p0
.end method

.method public static isAnimating()Z
    .registers 1

    .line 57
    sget-boolean v0, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sAnimating:Z

    return v0
.end method

.method public static isGpuZoomActive()Z
    .registers 9

    .line 61
    invoke-static {}, Landroid/os/SystemClock;->uptimeMillis()J

    move-result-wide v0

    .line 62
    sget-boolean v2, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sAnimating:Z

    const/4 v3, 0x1

    if-eqz v2, :cond_a

    return v3

    .line 63
    :cond_a
    sget-boolean v2, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sZoomInHold:Z

    const/4 v4, 0x0

    if-eqz v2, :cond_18

    .line 64
    sget-wide v5, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sHoldUntilMs:J

    cmp-long v2, v0, v5

    if-gtz v2, :cond_16

    return v3

    .line 65
    :cond_16
    sput-boolean v4, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sZoomInHold:Z

    .line 67
    :cond_18
    sget-boolean v2, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sPendingUncrop:Z

    if-eqz v2, :cond_3b

    .line 68
    sget-wide v5, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sUncropStartMs:J

    .line 69
    const-wide/16 v7, 0x0

    cmp-long v2, v5, v7

    if-nez v2, :cond_31

    .line 70
    sget-wide v5, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sUncropArmedMs:J

    sub-long/2addr v0, v5

    const-wide/16 v5, 0x3b6

    cmp-long v0, v0, v5

    if-gtz v0, :cond_2e

    return v3

    .line 71
    :cond_2e
    sput-boolean v4, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sPendingUncrop:Z

    goto :goto_3b

    .line 73
    :cond_31
    sub-long/2addr v0, v5

    sget-wide v5, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sUncropDurMs:J

    cmp-long v0, v0, v5

    if-gtz v0, :cond_39

    return v3

    .line 74
    :cond_39
    sput-boolean v4, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sPendingUncrop:Z

    .line 77
    :cond_3b
    :goto_3b
    return v4
.end method

.method public static onPreviewZoomRequest(Lcom/oplus/ocs/camera/producer/device/Camera2Impl;FLandroid/os/Handler;)F
    .registers 21

    .line 178
    move-object/from16 v0, p0

    if-eqz v0, :cond_26d

    invoke-virtual {v0}, Lcom/oplus/ocs/camera/producer/device/Camera2Impl;->dadaCanAnimateZoom()Z

    move-result v1

    if-nez v1, :cond_c

    goto/16 :goto_26d

    .line 188
    :cond_c
    invoke-static/range {p1 .. p1}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->clampZoom(F)F

    move-result v1

    .line 189
    invoke-static {}, Landroid/os/SystemClock;->uptimeMillis()J

    move-result-wide v2

    .line 190
    sget-wide v4, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sLastRequestMs:J

    sub-long v4, v2, v4

    .line 191
    sput-wide v2, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sLastRequestMs:J

    .line 194
    sget-boolean v6, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sAnimating:Z

    if-nez v6, :cond_22

    sget-boolean v6, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sPendingUncrop:Z

    if-eqz v6, :cond_38

    :cond_22
    sget-object v6, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sActiveCam:Lcom/oplus/ocs/camera/producer/device/Camera2Impl;

    if-ne v6, v0, :cond_38

    sget v6, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sTargetRatio:F

    sub-float v6, v1, v6

    invoke-static {v6}, Ljava/lang/Math;->abs(F)F

    move-result v6

    const v7, 0x3b03126f    # 0.002f

    cmpg-float v6, v6, v7

    if-gez v6, :cond_38

    .line 195
    sget v0, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sLastHalRatio:F

    return v0

    .line 198
    :cond_38
    sget-boolean v6, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sAnimating:Z

    if-nez v6, :cond_44

    sget-boolean v6, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sPendingUncrop:Z

    if-eqz v6, :cond_41

    goto :goto_44

    :cond_41
    sget v6, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sCurrentRatio:F

    goto :goto_48

    :cond_44
    :goto_44
    invoke-static {}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->getDisplayZoomRatio()F

    move-result v6

    .line 199
    :goto_48
    const v7, 0x3f19999a    # 0.6f

    cmpg-float v7, v6, v7

    if-ltz v7, :cond_55

    const/high16 v7, 0x41200000    # 10.0f

    cmpl-float v7, v6, v7

    if-lez v7, :cond_57

    .line 200
    :cond_55
    const/high16 v6, 0x3f800000    # 1.0f

    .line 202
    :cond_57
    sub-float v7, v1, v6

    invoke-static {v7}, Ljava/lang/Math;->abs(F)F

    move-result v7

    .line 205
    const v8, 0x3c75c28f    # 0.015f

    cmpg-float v8, v7, v8

    if-ltz v8, :cond_263

    const v8, 0x3df5c28f    # 0.12f

    cmpg-float v8, v7, v8

    if-gez v8, :cond_73

    const-wide/16 v8, 0x3c

    cmp-long v4, v4, v8

    if-gtz v4, :cond_73

    goto/16 :goto_263

    .line 213
    :cond_73
    invoke-static {}, Landroid/os/Looper;->myLooper()Landroid/os/Looper;

    move-result-object v4

    .line 214
    if-nez v4, :cond_83

    .line 215
    invoke-static {}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->cancel()V

    .line 216
    sput v1, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sCurrentRatio:F

    .line 217
    sput v1, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sTargetRatio:F

    .line 218
    sput v1, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sLastHalRatio:F

    .line 219
    return v1

    .line 222
    :cond_83
    sget-object v5, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sAnimHandler:Landroid/os/Handler;

    if-eqz v5, :cond_9f

    sget-object v5, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sAnimHandler:Landroid/os/Handler;

    invoke-virtual {v5}, Landroid/os/Handler;->getLooper()Landroid/os/Looper;

    move-result-object v5

    if-eq v5, v4, :cond_90

    goto :goto_9f

    .line 225
    :cond_90
    sget-object v4, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sPendingStep:Ljava/lang/Runnable;

    if-eqz v4, :cond_a9

    .line 226
    sget-object v4, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sAnimHandler:Landroid/os/Handler;

    sget-object v5, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sPendingStep:Ljava/lang/Runnable;

    invoke-virtual {v4, v5}, Landroid/os/Handler;->removeCallbacks(Ljava/lang/Runnable;)V

    .line 227
    const/4 v4, 0x0

    sput-object v4, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sPendingStep:Ljava/lang/Runnable;

    goto :goto_a9

    .line 223
    :cond_9f
    :goto_9f
    invoke-static {}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->cancel()V

    .line 224
    new-instance v5, Landroid/os/Handler;

    invoke-direct {v5, v4}, Landroid/os/Handler;-><init>(Landroid/os/Looper;)V

    sput-object v5, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sAnimHandler:Landroid/os/Handler;

    .line 230
    :cond_a9
    :goto_a9
    cmpg-float v4, v1, v6

    const/4 v5, 0x0

    const/4 v8, 0x1

    if-gez v4, :cond_b1

    move v4, v8

    goto :goto_b2

    :cond_b1
    move v4, v5

    .line 231
    :goto_b2
    const/high16 v9, 0x40100000    # 2.25f

    cmpg-float v10, v6, v9

    const/high16 v11, 0x40200000    # 2.5f

    if-gez v10, :cond_c0

    cmpl-float v10, v1, v11

    if-ltz v10, :cond_c0

    move v10, v8

    goto :goto_c1

    :cond_c0
    move v10, v5

    .line 232
    :goto_c1
    cmpl-float v11, v6, v11

    if-ltz v11, :cond_cb

    cmpg-float v9, v1, v9

    if-gez v9, :cond_cb

    move v9, v8

    goto :goto_cc

    :cond_cb
    move v9, v5

    .line 233
    :goto_cc
    const v11, 0x3f733333    # 0.95f

    cmpg-float v12, v6, v11

    if-gez v12, :cond_d7

    cmpl-float v12, v1, v11

    if-gez v12, :cond_df

    :cond_d7
    cmpl-float v12, v6, v11

    if-ltz v12, :cond_e1

    cmpg-float v11, v1, v11

    if-gez v11, :cond_e1

    :cond_df
    move v11, v8

    goto :goto_e2

    :cond_e1
    move v11, v5

    .line 234
    :goto_e2
    if-nez v10, :cond_eb

    if-nez v9, :cond_eb

    if-eqz v11, :cond_e9

    goto :goto_eb

    :cond_e9
    move v12, v5

    goto :goto_ec

    :cond_eb
    :goto_eb
    move v12, v8

    .line 237
    :goto_ec
    const-wide/16 v13, 0xeb

    const-wide/16 v15, 0xc3

    const v17, 0x3f99999a    # 1.2f

    if-eqz v10, :cond_fc

    .line 238
    cmpl-float v7, v7, v17

    if-ltz v7, :cond_fa

    goto :goto_11c

    :cond_fa
    move-wide v13, v15

    goto :goto_11c

    .line 239
    :cond_fc
    if-eqz v9, :cond_106

    .line 240
    cmpl-float v7, v7, v17

    if-ltz v7, :cond_104

    const-wide/16 v15, 0xe1

    :cond_104
    move-wide v13, v15

    goto :goto_11c

    .line 241
    :cond_106
    if-eqz v11, :cond_110

    .line 242
    cmpl-float v7, v7, v17

    if-ltz v7, :cond_10d

    goto :goto_11c

    :cond_10d
    const-wide/16 v13, 0xc8

    goto :goto_11c

    .line 243
    :cond_110
    const v9, 0x3ecccccd    # 0.4f

    cmpl-float v7, v7, v9

    if-ltz v7, :cond_11a

    .line 244
    const-wide/16 v13, 0xb9

    goto :goto_11c

    .line 246
    :cond_11a
    const-wide/16 v13, 0x78

    .line 249
    :goto_11c
    sput-object v0, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sActiveCam:Lcom/oplus/ocs/camera/producer/device/Camera2Impl;

    .line 250
    sput-object p2, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sCallbackHandler:Landroid/os/Handler;

    .line 251
    sput v6, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sStartRatio:F

    .line 252
    sput v1, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sTargetRatio:F

    .line 253
    sput-wide v13, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sDurationMs:J

    .line 254
    sput-wide v2, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sStartTimeMs:J

    .line 255
    sput-boolean v5, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sZoomInHold:Z

    .line 256
    sput-boolean v5, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sPendingUncrop:Z

    .line 257
    const-wide/16 v9, 0x0

    sput-wide v9, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sUncropStartMs:J

    .line 262
    const-string v0, "ms firstHal="

    const-string v7, " dur="

    const-string v11, " -> "

    const-string v15, "start "

    move/from16 p1, v5

    const-string v5, "DadaZoomAnim"

    if-eqz v4, :cond_197

    div-float v16, v6, v1

    const/high16 v17, 0x40600000    # 3.5f

    cmpg-float v16, v16, v17

    if-gtz v16, :cond_197

    .line 263
    sput-boolean p1, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sAnimating:Z

    .line 264
    sput-boolean v8, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sPendingUncrop:Z

    .line 265
    sput v6, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sUncropFrom:F

    .line 266
    sput v1, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sUncropTarget:F

    .line 267
    sput-wide v2, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sUncropArmedMs:J

    .line 268
    sput-wide v9, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sUncropStartMs:J

    .line 269
    sput-wide v13, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sUncropDurMs:J

    .line 270
    sput v1, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sCurrentRatio:F

    .line 271
    sput v1, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sLastHalRatio:F

    .line 272
    invoke-static {v6}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->round3(F)F

    move-result v2

    invoke-static {v1}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->round3(F)F

    move-result v3

    .line 273
    invoke-static {v1}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->round3(F)F

    move-result v4

    new-instance v6, Ljava/lang/StringBuilder;

    invoke-direct {v6}, Ljava/lang/StringBuilder;-><init>()V

    invoke-virtual {v6, v15}, Ljava/lang/StringBuilder;->append(Ljava/lang/String;)Ljava/lang/StringBuilder;

    move-result-object v6

    invoke-virtual {v6, v2}, Ljava/lang/StringBuilder;->append(F)Ljava/lang/StringBuilder;

    move-result-object v2

    invoke-virtual {v2, v11}, Ljava/lang/StringBuilder;->append(Ljava/lang/String;)Ljava/lang/StringBuilder;

    move-result-object v2

    invoke-virtual {v2, v3}, Ljava/lang/StringBuilder;->append(F)Ljava/lang/StringBuilder;

    move-result-object v2

    invoke-virtual {v2, v7}, Ljava/lang/StringBuilder;->append(Ljava/lang/String;)Ljava/lang/StringBuilder;

    move-result-object v2

    invoke-virtual {v2, v13, v14}, Ljava/lang/StringBuilder;->append(J)Ljava/lang/StringBuilder;

    move-result-object v2

    invoke-virtual {v2, v0}, Ljava/lang/StringBuilder;->append(Ljava/lang/String;)Ljava/lang/StringBuilder;

    move-result-object v0

    invoke-virtual {v0, v4}, Ljava/lang/StringBuilder;->append(F)Ljava/lang/StringBuilder;

    move-result-object v0

    const-string v2, " [synced-uncrop]"

    invoke-virtual {v0, v2}, Ljava/lang/StringBuilder;->append(Ljava/lang/String;)Ljava/lang/StringBuilder;

    move-result-object v0

    invoke-virtual {v0}, Ljava/lang/StringBuilder;->toString()Ljava/lang/String;

    move-result-object v0

    .line 272
    invoke-static {v5, v0}, Landroid/util/Log;->i(Ljava/lang/String;Ljava/lang/String;)I

    .line 274
    return v1

    .line 280
    :cond_197
    if-nez v4, :cond_1f6

    if-eqz v12, :cond_1f6

    .line 281
    sput-boolean v8, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sAnimating:Z

    .line 282
    sput-boolean v8, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sZoomInHold:Z

    .line 283
    add-long/2addr v2, v13

    const-wide/16 v9, 0x352

    add-long/2addr v9, v2

    sput-wide v9, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sHoldUntilMs:J

    .line 284
    sput v1, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sCurrentRatio:F

    .line 285
    sput v1, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sLastHalRatio:F

    .line 286
    sput v8, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sStepCount:I

    .line 287
    invoke-static {v6}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->round3(F)F

    move-result v4

    invoke-static {v1}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->round3(F)F

    move-result v6

    .line 288
    invoke-static {v1}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->round3(F)F

    move-result v8

    new-instance v9, Ljava/lang/StringBuilder;

    invoke-direct {v9}, Ljava/lang/StringBuilder;-><init>()V

    invoke-virtual {v9, v15}, Ljava/lang/StringBuilder;->append(Ljava/lang/String;)Ljava/lang/StringBuilder;

    move-result-object v9

    invoke-virtual {v9, v4}, Ljava/lang/StringBuilder;->append(F)Ljava/lang/StringBuilder;

    move-result-object v4

    invoke-virtual {v4, v11}, Ljava/lang/StringBuilder;->append(Ljava/lang/String;)Ljava/lang/StringBuilder;

    move-result-object v4

    invoke-virtual {v4, v6}, Ljava/lang/StringBuilder;->append(F)Ljava/lang/StringBuilder;

    move-result-object v4

    invoke-virtual {v4, v7}, Ljava/lang/StringBuilder;->append(Ljava/lang/String;)Ljava/lang/StringBuilder;

    move-result-object v4

    invoke-virtual {v4, v13, v14}, Ljava/lang/StringBuilder;->append(J)Ljava/lang/StringBuilder;

    move-result-object v4

    invoke-virtual {v4, v0}, Ljava/lang/StringBuilder;->append(Ljava/lang/String;)Ljava/lang/StringBuilder;

    move-result-object v0

    invoke-virtual {v0, v8}, Ljava/lang/StringBuilder;->append(F)Ljava/lang/StringBuilder;

    move-result-object v0

    const-string v4, " [direct-cross-in+hold]"

    invoke-virtual {v0, v4}, Ljava/lang/StringBuilder;->append(Ljava/lang/String;)Ljava/lang/StringBuilder;

    move-result-object v0

    invoke-virtual {v0}, Ljava/lang/StringBuilder;->toString()Ljava/lang/String;

    move-result-object v0

    .line 287
    invoke-static {v5, v0}, Landroid/util/Log;->i(Ljava/lang/String;Ljava/lang/String;)I

    .line 289
    new-instance v0, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator$1;

    invoke-direct {v0}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator$1;-><init>()V

    .line 297
    sput-object v0, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sPendingStep:Ljava/lang/Runnable;

    .line 298
    sget-object v4, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sAnimHandler:Landroid/os/Handler;

    invoke-virtual {v4, v0, v2, v3}, Landroid/os/Handler;->postAtTime(Ljava/lang/Runnable;J)Z

    .line 299
    return v1

    .line 304
    :cond_1f6
    sput-boolean v8, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sAnimating:Z

    .line 305
    xor-int/lit8 v9, v4, 0x1

    sput-boolean v9, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sZoomInHold:Z

    .line 306
    add-long v9, v2, v13

    const-wide/16 v16, 0x104

    add-long v9, v9, v16

    sput-wide v9, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sHoldUntilMs:J

    .line 307
    const-wide/16 v9, 0x10

    add-long/2addr v2, v9

    sput-wide v2, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sNextTickMs:J

    .line 308
    sput v8, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sStepCount:I

    .line 309
    if-eqz v4, :cond_211

    const v2, 0x3ee66666    # 0.45f

    goto :goto_214

    :cond_211
    const v2, 0x3e4ccccd    # 0.2f

    :goto_214
    invoke-static {v6, v1, v2}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->interpSmoothLog(FFF)F

    move-result v2

    .line 310
    sput v6, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sCurrentRatio:F

    .line 311
    sput v2, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sLastHalRatio:F

    .line 313
    invoke-static {v6}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->round3(F)F

    move-result v3

    invoke-static {v1}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->round3(F)F

    move-result v1

    .line 314
    invoke-static {v2}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->round3(F)F

    move-result v4

    new-instance v6, Ljava/lang/StringBuilder;

    invoke-direct {v6}, Ljava/lang/StringBuilder;-><init>()V

    invoke-virtual {v6, v15}, Ljava/lang/StringBuilder;->append(Ljava/lang/String;)Ljava/lang/StringBuilder;

    move-result-object v6

    invoke-virtual {v6, v3}, Ljava/lang/StringBuilder;->append(F)Ljava/lang/StringBuilder;

    move-result-object v3

    invoke-virtual {v3, v11}, Ljava/lang/StringBuilder;->append(Ljava/lang/String;)Ljava/lang/StringBuilder;

    move-result-object v3

    invoke-virtual {v3, v1}, Ljava/lang/StringBuilder;->append(F)Ljava/lang/StringBuilder;

    move-result-object v1

    invoke-virtual {v1, v7}, Ljava/lang/StringBuilder;->append(Ljava/lang/String;)Ljava/lang/StringBuilder;

    move-result-object v1

    invoke-virtual {v1, v13, v14}, Ljava/lang/StringBuilder;->append(J)Ljava/lang/StringBuilder;

    move-result-object v1

    invoke-virtual {v1, v0}, Ljava/lang/StringBuilder;->append(Ljava/lang/String;)Ljava/lang/StringBuilder;

    move-result-object v0

    invoke-virtual {v0, v4}, Ljava/lang/StringBuilder;->append(F)Ljava/lang/StringBuilder;

    move-result-object v0

    invoke-virtual {v0}, Ljava/lang/StringBuilder;->toString()Ljava/lang/String;

    move-result-object v0

    .line 313
    invoke-static {v5, v0}, Landroid/util/Log;->i(Ljava/lang/String;Ljava/lang/String;)I

    .line 316
    new-instance v0, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator$2;

    invoke-direct {v0}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator$2;-><init>()V

    .line 368
    sput-object v0, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sPendingStep:Ljava/lang/Runnable;

    .line 369
    sget-object v1, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sAnimHandler:Landroid/os/Handler;

    sget-wide v3, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sNextTickMs:J

    invoke-virtual {v1, v0, v3, v4}, Landroid/os/Handler;->postAtTime(Ljava/lang/Runnable;J)Z

    .line 370
    return v2

    .line 206
    :cond_263
    :goto_263
    invoke-static {}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->cancel()V

    .line 207
    sput v1, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sCurrentRatio:F

    .line 208
    sput v1, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sTargetRatio:F

    .line 209
    sput v1, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sLastHalRatio:F

    .line 210
    return v1

    .line 179
    :cond_26d
    :goto_26d
    invoke-static {}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->cancel()V

    .line 180
    const/4 v0, 0x0

    cmpl-float v0, p1, v0

    if-lez v0, :cond_27b

    .line 181
    sput p1, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sCurrentRatio:F

    .line 182
    sput p1, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sTargetRatio:F

    .line 183
    sput p1, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sLastHalRatio:F

    .line 185
    :cond_27b
    return p1
.end method

.method public static onStillCaptureZoom(F)F
    .registers 2

    .line 166
    sget-boolean v0, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sAnimating:Z

    if-nez v0, :cond_e

    sget-boolean v0, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sZoomInHold:Z

    if-nez v0, :cond_e

    sget-boolean v0, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sPendingUncrop:Z

    if-eqz v0, :cond_d

    goto :goto_e

    .line 174
    :cond_d
    return p0

    .line 167
    :cond_e
    :goto_e
    const/4 v0, 0x0

    cmpl-float v0, p0, v0

    if-lez v0, :cond_14

    goto :goto_16

    :cond_14
    sget p0, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sTargetRatio:F

    .line 168
    :goto_16
    invoke-static {}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->cancel()V

    .line 169
    sput p0, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sCurrentRatio:F

    .line 170
    sput p0, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sTargetRatio:F

    .line 171
    sput p0, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sLastHalRatio:F

    .line 172
    return p0
.end method

.method public static reset()V
    .registers 2

    .line 156
    invoke-static {}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->cancel()V

    .line 157
    const/high16 v0, 0x3f800000    # 1.0f

    sput v0, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sStartRatio:F

    .line 158
    sput v0, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sCurrentRatio:F

    .line 159
    sput v0, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sTargetRatio:F

    .line 160
    sput v0, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sLastHalRatio:F

    .line 161
    const-wide/16 v0, 0x0

    sput-wide v0, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sLastRequestMs:J

    .line 162
    sput-wide v0, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sHoldUntilMs:J

    .line 163
    return-void
.end method

.method private static round3(F)F
    .registers 2

    .line 390
    const/high16 v0, 0x447a0000    # 1000.0f

    mul-float/2addr p0, v0

    invoke-static {p0}, Ljava/lang/Math;->round(F)I

    move-result p0

    int-to-float p0, p0

    div-float/2addr p0, v0

    return p0
.end method
