.class public final Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;
.super Ljava/lang/Object;
.source "DadaZoomAnimator.java"


# static fields
.field private static final FRAME_MS:J = 0x10L

.field private static final TAG:Ljava/lang/String; = "DadaZoomAnim"

.field private static sActiveCam:Lcom/oplus/ocs/camera/producer/device/Camera2Impl;

.field private static sAnimHandler:Landroid/os/Handler;

.field private static volatile sAnimating:Z

.field private static sCallbackHandler:Landroid/os/Handler;

.field private static volatile sCurrentRatio:F

.field private static volatile sDurationMs:J

.field private static volatile sLastHalRatio:F

.field private static sLastRequestMs:J

.field private static sNextTickMs:J

.field private static sPendingStep:Ljava/lang/Runnable;

.field private static volatile sStartRatio:F

.field private static volatile sStartTimeMs:J

.field private static sStepCount:I

.field private static volatile sTargetRatio:F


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
    .registers 5

    .line 28
    const/4 v0, 0x0

    sput-boolean v0, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sAnimating:Z

    .line 30
    const/high16 v1, 0x3f800000    # 1.0f

    sput v1, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sStartRatio:F

    .line 31
    sput v1, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sCurrentRatio:F

    .line 32
    sput v1, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sTargetRatio:F

    .line 33
    sput v1, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sLastHalRatio:F

    .line 34
    const-wide/16 v1, 0x0

    sput-wide v1, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sStartTimeMs:J

    .line 35
    const-wide/16 v3, 0xb9

    sput-wide v3, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sDurationMs:J

    .line 37
    sput-wide v1, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sNextTickMs:J

    .line 38
    sput-wide v1, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sLastRequestMs:J

    .line 39
    const/4 v1, 0x0

    sput-object v1, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sActiveCam:Lcom/oplus/ocs/camera/producer/device/Camera2Impl;

    .line 40
    sput-object v1, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sCallbackHandler:Landroid/os/Handler;

    .line 41
    sput v0, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sStepCount:I

    return-void
.end method

.method private constructor <init>()V
    .registers 1

    .line 43
    invoke-direct {p0}, Ljava/lang/Object;-><init>()V

    return-void
.end method

.method public static cancel()V
    .registers 2

    .line 67
    sget-object v0, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sAnimHandler:Landroid/os/Handler;

    if-eqz v0, :cond_f

    sget-object v0, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sPendingStep:Ljava/lang/Runnable;

    if-eqz v0, :cond_f

    .line 68
    sget-object v0, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sAnimHandler:Landroid/os/Handler;

    sget-object v1, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sPendingStep:Ljava/lang/Runnable;

    invoke-virtual {v0, v1}, Landroid/os/Handler;->removeCallbacks(Ljava/lang/Runnable;)V

    .line 70
    :cond_f
    const/4 v0, 0x0

    sput-object v0, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sPendingStep:Ljava/lang/Runnable;

    .line 71
    const/4 v1, 0x0

    sput-boolean v1, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sAnimating:Z

    .line 72
    sput-object v0, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sActiveCam:Lcom/oplus/ocs/camera/producer/device/Camera2Impl;

    .line 73
    sput-object v0, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sCallbackHandler:Landroid/os/Handler;

    .line 74
    return-void
.end method

.method private static clampZoom(F)F
    .registers 3

    .line 261
    const v0, 0x3f19999a    # 0.6f

    cmpg-float v1, p0, v0

    if-gez v1, :cond_8

    return v0

    .line 262
    :cond_8
    const/high16 v0, 0x41200000    # 10.0f

    cmpl-float v1, p0, v0

    if-lez v1, :cond_f

    return v0

    .line 263
    :cond_f
    return p0
.end method

.method public static getDisplayZoomRatio()F
    .registers 1

    .line 59
    sget v0, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sCurrentRatio:F

    return v0
.end method

.method public static getDisplayZoomRatioForRes(F)F
    .registers 2

    .line 63
    const/high16 v0, 0x3f000000    # 0.5f

    cmpl-float v0, p0, v0

    if-lez v0, :cond_7

    goto :goto_9

    :cond_7
    sget p0, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sCurrentRatio:F

    :goto_9
    return p0
.end method

.method private static interpSmoothLog(FFF)F
    .registers 11

    .line 267
    float-to-double v0, p2

    .line 268
    const-wide/high16 v2, 0x3ff0000000000000L    # 1.0

    sub-double v4, v2, v0

    .line 269
    mul-double v6, v4, v4

    mul-double/2addr v6, v4

    sub-double v4, v2, v6

    .line 270
    const-wide v6, 0x400921fb54442d18L    # Math.PI

    mul-double/2addr v0, v6

    invoke-static {v0, v1}, Ljava/lang/Math;->cos(D)D

    move-result-wide v0

    sub-double/2addr v2, v0

    const-wide/high16 v0, 0x3fe0000000000000L    # 0.5

    mul-double/2addr v2, v0

    .line 271
    const-wide v0, 0x3fe4cccccccccccdL    # 0.65

    mul-double/2addr v4, v0

    const-wide v0, 0x3fd6666666666666L    # 0.35

    mul-double/2addr v2, v0

    add-double/2addr v4, v2

    .line 272
    float-to-double v0, p0

    float-to-double p0, p1

    div-double/2addr p0, v0

    invoke-static {p0, p1, v4, v5}, Ljava/lang/Math;->pow(DD)D

    move-result-wide p0

    mul-double/2addr v0, p0

    .line 273
    double-to-float p0, v0

    invoke-static {p0}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->clampZoom(F)F

    move-result p0

    return p0
.end method

.method public static isAnimating()Z
    .registers 1

    .line 46
    sget-boolean v0, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sAnimating:Z

    return v0
.end method

.method public static isGpuZoomActive()Z
    .registers 1

    .line 55
    const/4 v0, 0x0

    return v0
.end method

.method public static onPreviewZoomRequest(Lcom/oplus/ocs/camera/producer/device/Camera2Impl;FLandroid/os/Handler;)F
    .registers 15

    .line 98
    if-eqz p0, :cond_1ce

    invoke-virtual {p0}, Lcom/oplus/ocs/camera/producer/device/Camera2Impl;->dadaCanAnimateZoom()Z

    move-result v0

    if-nez v0, :cond_a

    goto/16 :goto_1ce

    .line 108
    :cond_a
    invoke-static {p1}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->clampZoom(F)F

    move-result p1

    .line 109
    invoke-static {}, Landroid/os/SystemClock;->uptimeMillis()J

    move-result-wide v0

    .line 110
    sget-wide v2, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sLastRequestMs:J

    sub-long v2, v0, v2

    .line 111
    sput-wide v0, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sLastRequestMs:J

    .line 114
    sget-boolean v4, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sAnimating:Z

    if-eqz v4, :cond_32

    sget-object v4, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sActiveCam:Lcom/oplus/ocs/camera/producer/device/Camera2Impl;

    if-ne v4, p0, :cond_32

    sget v4, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sTargetRatio:F

    sub-float v4, p1, v4

    invoke-static {v4}, Ljava/lang/Math;->abs(F)F

    move-result v4

    const v5, 0x3b03126f    # 0.002f

    cmpg-float v4, v4, v5

    if-gez v4, :cond_32

    .line 115
    sget p0, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sLastHalRatio:F

    return p0

    .line 118
    :cond_32
    sget v4, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sCurrentRatio:F

    .line 119
    const v5, 0x3f19999a    # 0.6f

    cmpg-float v5, v4, v5

    const/high16 v6, 0x3f800000    # 1.0f

    if-ltz v5, :cond_43

    const/high16 v5, 0x41200000    # 10.0f

    cmpl-float v5, v4, v5

    if-lez v5, :cond_44

    .line 120
    :cond_43
    move v4, v6

    .line 122
    :cond_44
    sub-float v5, p1, v4

    invoke-static {v5}, Ljava/lang/Math;->abs(F)F

    move-result v5

    .line 125
    const v7, 0x3c75c28f    # 0.015f

    cmpg-float v7, v5, v7

    if-ltz v7, :cond_1c4

    const v7, 0x3df5c28f    # 0.12f

    cmpg-float v5, v5, v7

    if-gez v5, :cond_60

    const-wide/16 v7, 0x3c

    cmp-long v2, v2, v7

    if-gtz v2, :cond_60

    goto/16 :goto_1c4

    .line 133
    :cond_60
    invoke-static {}, Landroid/os/Looper;->myLooper()Landroid/os/Looper;

    move-result-object v2

    .line 134
    if-nez v2, :cond_70

    .line 135
    invoke-static {}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->cancel()V

    .line 136
    sput p1, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sCurrentRatio:F

    .line 137
    sput p1, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sTargetRatio:F

    .line 138
    sput p1, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sLastHalRatio:F

    .line 139
    return p1

    .line 142
    :cond_70
    sget-object v3, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sAnimHandler:Landroid/os/Handler;

    if-eqz v3, :cond_8c

    sget-object v3, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sAnimHandler:Landroid/os/Handler;

    invoke-virtual {v3}, Landroid/os/Handler;->getLooper()Landroid/os/Looper;

    move-result-object v3

    if-eq v3, v2, :cond_7d

    goto :goto_8c

    .line 145
    :cond_7d
    sget-object v2, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sPendingStep:Ljava/lang/Runnable;

    if-eqz v2, :cond_96

    .line 146
    sget-object v2, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sAnimHandler:Landroid/os/Handler;

    sget-object v3, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sPendingStep:Ljava/lang/Runnable;

    invoke-virtual {v2, v3}, Landroid/os/Handler;->removeCallbacks(Ljava/lang/Runnable;)V

    .line 147
    const/4 v2, 0x0

    sput-object v2, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sPendingStep:Ljava/lang/Runnable;

    goto :goto_96

    .line 143
    :cond_8c
    :goto_8c
    invoke-static {}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->cancel()V

    .line 144
    new-instance v3, Landroid/os/Handler;

    invoke-direct {v3, v2}, Landroid/os/Handler;-><init>(Landroid/os/Looper;)V

    sput-object v3, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sAnimHandler:Landroid/os/Handler;

    .line 154
    :cond_96
    :goto_96
    const v2, 0x3ff33333    # 1.9f

    cmpl-float v3, v4, v2

    const/4 v5, 0x1

    const v7, 0x3f866666    # 1.05f

    const v8, 0x3f266666    # 0.65f

    const/high16 v9, 0x40200000    # 2.5f

    if-ltz v3, :cond_b4

    cmpg-float v3, v4, v9

    if-gez v3, :cond_b4

    cmpl-float v3, p1, v9

    if-ltz v3, :cond_b4

    const/high16 v3, 0x40300000    # 2.75f

    cmpg-float v3, p1, v3

    if-lez v3, :cond_e1

    :cond_b4
    cmpl-float v3, v4, v9

    if-ltz v3, :cond_c0

    cmpl-float v10, p1, v2

    if-ltz v10, :cond_c0

    cmpg-float v10, p1, v9

    if-ltz v10, :cond_e1

    :cond_c0
    cmpg-float v10, v4, v7

    const v11, 0x3f733333    # 0.95f

    if-gtz v10, :cond_cf

    cmpl-float v10, v4, v11

    if-ltz v10, :cond_cf

    cmpg-float v10, p1, v8

    if-lez v10, :cond_e1

    :cond_cf
    cmpg-float v10, v4, v8

    if-gtz v10, :cond_db

    cmpl-float v10, p1, v11

    if-ltz v10, :cond_db

    cmpg-float v10, p1, v7

    if-lez v10, :cond_e1

    :cond_db
    if-ltz v3, :cond_e3

    cmpg-float v3, p1, v8

    if-gtz v3, :cond_e3

    :cond_e1
    move v3, v5

    goto :goto_e4

    :cond_e3
    const/4 v3, 0x0

    .line 161
    :goto_e4
    const-string v10, " -> "

    const-string v11, "DadaZoomAnim"

    if-eqz v3, :cond_11a

    .line 162
    invoke-static {}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->cancel()V

    .line 163
    sput p1, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sCurrentRatio:F

    .line 164
    sput p1, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sTargetRatio:F

    .line 165
    sput p1, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sLastHalRatio:F

    .line 166
    invoke-static {v4}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->round3(F)F

    move-result p0

    invoke-static {p1}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->round3(F)F

    move-result p2

    new-instance v0, Ljava/lang/StringBuilder;

    invoke-direct {v0}, Ljava/lang/StringBuilder;-><init>()V

    const-string v1, "direct-optical "

    invoke-virtual {v0, v1}, Ljava/lang/StringBuilder;->append(Ljava/lang/String;)Ljava/lang/StringBuilder;

    move-result-object v0

    invoke-virtual {v0, p0}, Ljava/lang/StringBuilder;->append(F)Ljava/lang/StringBuilder;

    move-result-object p0

    invoke-virtual {p0, v10}, Ljava/lang/StringBuilder;->append(Ljava/lang/String;)Ljava/lang/StringBuilder;

    move-result-object p0

    invoke-virtual {p0, p2}, Ljava/lang/StringBuilder;->append(F)Ljava/lang/StringBuilder;

    move-result-object p0

    invoke-virtual {p0}, Ljava/lang/StringBuilder;->toString()Ljava/lang/String;

    move-result-object p0

    invoke-static {v11, p0}, Landroid/util/Log;->i(Ljava/lang/String;Ljava/lang/String;)I

    .line 167
    return p1

    .line 175
    :cond_11a
    nop

    .line 176
    cmpl-float v3, v4, v9

    if-ltz v3, :cond_126

    cmpg-float v2, p1, v2

    if-gez v2, :cond_126

    .line 177
    const/high16 v6, 0x40000000    # 2.0f

    goto :goto_130

    .line 178
    :cond_126
    cmpg-float v2, v4, v8

    if-gtz v2, :cond_12f

    cmpl-float v2, p1, v7

    if-lez v2, :cond_12f

    .line 179
    goto :goto_130

    .line 182
    :cond_12f
    move v6, v4

    :goto_130
    sub-float v2, p1, v6

    invoke-static {v2}, Ljava/lang/Math;->abs(F)F

    move-result v2

    .line 183
    const v3, 0x3f99999a    # 1.2f

    cmpl-float v3, v2, v3

    if-ltz v3, :cond_140

    const-wide/16 v2, 0xc8

    goto :goto_14c

    :cond_140
    const v3, 0x3ecccccd    # 0.4f

    cmpl-float v2, v2, v3

    if-ltz v2, :cond_14a

    const-wide/16 v2, 0xb9

    goto :goto_14c

    :cond_14a
    const-wide/16 v2, 0x78

    .line 185
    :goto_14c
    sput-object p0, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sActiveCam:Lcom/oplus/ocs/camera/producer/device/Camera2Impl;

    .line 186
    sput-object p2, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sCallbackHandler:Landroid/os/Handler;

    .line 187
    sput v6, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sStartRatio:F

    .line 188
    sput p1, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sTargetRatio:F

    .line 189
    sput-wide v2, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sDurationMs:J

    .line 190
    sput-wide v0, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sStartTimeMs:J

    .line 191
    sput-boolean v5, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sAnimating:Z

    .line 192
    const-wide/16 v7, 0x10

    add-long/2addr v0, v7

    sput-wide v0, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sNextTickMs:J

    .line 193
    sput v5, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sStepCount:I

    .line 195
    cmpl-float p0, v6, v4

    if-eqz p0, :cond_166

    goto :goto_16d

    :cond_166
    const p0, 0x3e0f5c29    # 0.14f

    invoke-static {v6, p1, p0}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->interpSmoothLog(FFF)F

    move-result v6

    .line 196
    :goto_16d
    sput v6, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sCurrentRatio:F

    .line 197
    sput v6, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sLastHalRatio:F

    .line 199
    invoke-static {v4}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->round3(F)F

    move-result p0

    invoke-static {p1}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->round3(F)F

    move-result p1

    .line 200
    invoke-static {v6}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->round3(F)F

    move-result p2

    new-instance v0, Ljava/lang/StringBuilder;

    invoke-direct {v0}, Ljava/lang/StringBuilder;-><init>()V

    const-string v1, "start "

    invoke-virtual {v0, v1}, Ljava/lang/StringBuilder;->append(Ljava/lang/String;)Ljava/lang/StringBuilder;

    move-result-object v0

    invoke-virtual {v0, p0}, Ljava/lang/StringBuilder;->append(F)Ljava/lang/StringBuilder;

    move-result-object p0

    invoke-virtual {p0, v10}, Ljava/lang/StringBuilder;->append(Ljava/lang/String;)Ljava/lang/StringBuilder;

    move-result-object p0

    invoke-virtual {p0, p1}, Ljava/lang/StringBuilder;->append(F)Ljava/lang/StringBuilder;

    move-result-object p0

    const-string p1, " dur="

    invoke-virtual {p0, p1}, Ljava/lang/StringBuilder;->append(Ljava/lang/String;)Ljava/lang/StringBuilder;

    move-result-object p0

    invoke-virtual {p0, v2, v3}, Ljava/lang/StringBuilder;->append(J)Ljava/lang/StringBuilder;

    move-result-object p0

    const-string p1, "ms firstHal="

    invoke-virtual {p0, p1}, Ljava/lang/StringBuilder;->append(Ljava/lang/String;)Ljava/lang/StringBuilder;

    move-result-object p0

    invoke-virtual {p0, p2}, Ljava/lang/StringBuilder;->append(F)Ljava/lang/StringBuilder;

    move-result-object p0

    const-string p1, " [monotonic-hw]"

    invoke-virtual {p0, p1}, Ljava/lang/StringBuilder;->append(Ljava/lang/String;)Ljava/lang/StringBuilder;

    move-result-object p0

    invoke-virtual {p0}, Ljava/lang/StringBuilder;->toString()Ljava/lang/String;

    move-result-object p0

    .line 199
    invoke-static {v11, p0}, Landroid/util/Log;->i(Ljava/lang/String;Ljava/lang/String;)I

    .line 202
    new-instance p0, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator$1;

    invoke-direct {p0}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator$1;-><init>()V

    .line 255
    sput-object p0, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sPendingStep:Ljava/lang/Runnable;

    .line 256
    sget-object p1, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sAnimHandler:Landroid/os/Handler;

    sget-wide v0, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sNextTickMs:J

    invoke-virtual {p1, p0, v0, v1}, Landroid/os/Handler;->postAtTime(Ljava/lang/Runnable;J)Z

    .line 257
    return v6

    .line 126
    :cond_1c4
    :goto_1c4
    invoke-static {}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->cancel()V

    .line 127
    sput p1, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sCurrentRatio:F

    .line 128
    sput p1, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sTargetRatio:F

    .line 129
    sput p1, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sLastHalRatio:F

    .line 130
    return p1

    .line 99
    :cond_1ce
    :goto_1ce
    invoke-static {}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->cancel()V

    .line 100
    const/4 p0, 0x0

    cmpl-float p0, p1, p0

    if-lez p0, :cond_1dc

    .line 101
    sput p1, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sCurrentRatio:F

    .line 102
    sput p1, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sTargetRatio:F

    .line 103
    sput p1, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sLastHalRatio:F

    .line 105
    :cond_1dc
    return p1
.end method

.method public static onStillCaptureZoom(F)F
    .registers 2

    .line 86
    sget-boolean v0, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sAnimating:Z

    if-eqz v0, :cond_16

    .line 87
    const/4 v0, 0x0

    cmpl-float v0, p0, v0

    if-lez v0, :cond_a

    goto :goto_c

    :cond_a
    sget p0, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sTargetRatio:F

    .line 88
    :goto_c
    invoke-static {}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->cancel()V

    .line 89
    sput p0, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sCurrentRatio:F

    .line 90
    sput p0, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sTargetRatio:F

    .line 91
    sput p0, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sLastHalRatio:F

    .line 92
    return p0

    .line 94
    :cond_16
    return p0
.end method

.method public static reset()V
    .registers 2

    .line 77
    invoke-static {}, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->cancel()V

    .line 78
    const/high16 v0, 0x3f800000    # 1.0f

    sput v0, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sStartRatio:F

    .line 79
    sput v0, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sCurrentRatio:F

    .line 80
    sput v0, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sTargetRatio:F

    .line 81
    sput v0, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sLastHalRatio:F

    .line 82
    const-wide/16 v0, 0x0

    sput-wide v0, Lcom/oplus/ocs/camera/producer/device/DadaZoomAnimator;->sLastRequestMs:J

    .line 83
    return-void
.end method

.method private static round3(F)F
    .registers 2

    .line 277
    const/high16 v0, 0x447a0000    # 1000.0f

    mul-float/2addr p0, v0

    invoke-static {p0}, Ljava/lang/Math;->round(F)I

    move-result p0

    int-to-float p0, p0

    div-float/2addr p0, v0

    return p0
.end method
