.class public Lcom/sonymobile/extmonitorapp/uvc/UvcCapability;
.super Lcom/sonymobile/extmonitorapp/capability/Capability;
.source "UvcCapability.java"


# instance fields
.field private final mUvcFps:I

.field private final mUvcH:I

.field private final mUvcW:I


# direct methods
.method public constructor <init>(Landroid/content/Context;Landroid/hardware/camera2/CameraManager;Ljava/lang/String;III)V
    .locals 0

    invoke-direct {p0, p1, p2, p3}, Lcom/sonymobile/extmonitorapp/capability/Capability;-><init>(Landroid/content/Context;Landroid/hardware/camera2/CameraManager;Ljava/lang/String;)V

    iput p4, p0, Lcom/sonymobile/extmonitorapp/uvc/UvcCapability;->mUvcW:I

    iput p5, p0, Lcom/sonymobile/extmonitorapp/uvc/UvcCapability;->mUvcH:I

    iput p6, p0, Lcom/sonymobile/extmonitorapp/uvc/UvcCapability;->mUvcFps:I

    return-void
.end method

.method private uvcFps()Landroid/util/Range;
    .locals 3

    iget v0, p0, Lcom/sonymobile/extmonitorapp/uvc/UvcCapability;->mUvcFps:I

    invoke-static {v0}, Ljava/lang/Integer;->valueOf(I)Ljava/lang/Integer;

    move-result-object v1

    invoke-static {v0}, Ljava/lang/Integer;->valueOf(I)Ljava/lang/Integer;

    move-result-object v0

    new-instance v2, Landroid/util/Range;

    invoke-direct {v2, v1, v0}, Landroid/util/Range;-><init>(Ljava/lang/Comparable;Ljava/lang/Comparable;)V

    return-object v2
.end method

.method private uvcSize()Landroid/util/Size;
    .locals 3

    new-instance v0, Landroid/util/Size;

    iget v1, p0, Lcom/sonymobile/extmonitorapp/uvc/UvcCapability;->mUvcW:I

    iget v2, p0, Lcom/sonymobile/extmonitorapp/uvc/UvcCapability;->mUvcH:I

    invoke-direct {v0, v1, v2}, Landroid/util/Size;-><init>(II)V

    return-object v0
.end method


# virtual methods
.method public getAvailableManualDataSpaceList()Ljava/util/List;
    .locals 1

    const/4 v0, 0x0

    return-object v0
.end method

.method public getFps(Lcom/sonymobile/extmonitorapp/preferences/Preferences$KeyEnum$Fps;)Landroid/util/Range;
    .locals 1

    invoke-direct {p0}, Lcom/sonymobile/extmonitorapp/uvc/UvcCapability;->uvcFps()Landroid/util/Range;

    move-result-object v0

    return-object v0
.end method

.method public getPreviewFps(Landroid/util/Size;Ljava/lang/String;)Landroid/util/Range;
    .locals 1

    invoke-direct {p0}, Lcom/sonymobile/extmonitorapp/uvc/UvcCapability;->uvcFps()Landroid/util/Range;

    move-result-object v0

    return-object v0
.end method

.method public getPreviewSize()Landroid/util/Size;
    .locals 1

    invoke-direct {p0}, Lcom/sonymobile/extmonitorapp/uvc/UvcCapability;->uvcSize()Landroid/util/Size;

    move-result-object v0

    return-object v0
.end method

.method public getRecommendDataSpace()Lcom/sonymobile/extmonitorapp/preferences/Preferences$KeyEnum$ColorSpaceAndHdrMode;
    .locals 1

    const/4 v0, 0x0

    return-object v0
.end method

.method public getRecordingFps(Landroid/util/Size;Ljava/lang/String;)Landroid/util/Range;
    .locals 1

    invoke-direct {p0}, Lcom/sonymobile/extmonitorapp/uvc/UvcCapability;->uvcFps()Landroid/util/Range;

    move-result-object v0

    return-object v0
.end method

.method public getRecordingSize()Landroid/util/Size;
    .locals 1

    invoke-direct {p0}, Lcom/sonymobile/extmonitorapp/uvc/UvcCapability;->uvcSize()Landroid/util/Size;

    move-result-object v0

    return-object v0
.end method

.method public getStreamingFps(Landroid/util/Size;Ljava/lang/String;)Landroid/util/Range;
    .locals 1

    invoke-direct {p0}, Lcom/sonymobile/extmonitorapp/uvc/UvcCapability;->uvcFps()Landroid/util/Range;

    move-result-object v0

    return-object v0
.end method

.method public getStreamingSize()Landroid/util/Size;
    .locals 1

    invoke-direct {p0}, Lcom/sonymobile/extmonitorapp/uvc/UvcCapability;->uvcSize()Landroid/util/Size;

    move-result-object v0

    return-object v0
.end method

.method public getZoomPreviewSize(Landroid/util/Size;)Landroid/util/Size;
    .locals 0

    return-object p1
.end method
