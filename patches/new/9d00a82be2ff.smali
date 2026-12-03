.class public Lcom/sonymobile/extmonitorapp/uvc/UvcCamera2;
.super Lcom/pedro/rtplibrary/rtmp/RtmpCamera2;
.source "UvcCamera2.java"


# instance fields
.field private mUvcChecker:Ljava/lang/Object;


# direct methods
.method public constructor <init>(Landroid/view/SurfaceView;Lcom/pedro/rtmp/utils/ConnectCheckerRtmp;)V
    .locals 0

    invoke-direct {p0, p1, p2}, Lcom/pedro/rtplibrary/rtmp/RtmpCamera2;-><init>(Landroid/view/SurfaceView;Lcom/pedro/rtmp/utils/ConnectCheckerRtmp;)V

    iput-object p2, p0, Lcom/sonymobile/extmonitorapp/uvc/UvcCamera2;->mUvcChecker:Ljava/lang/Object;

    return-void
.end method


# virtual methods
.method public isRecording()Z
    .locals 1

    invoke-static {}, Lcom/sonymobile/extmonitorapp/uvc/UvcRecorder;->isRecording()Z

    move-result v0

    return v0
.end method

.method public prepareAudio(IIZ)Z
    .locals 1

    invoke-static {p1, p2, p3}, Lcom/sonymobile/extmonitorapp/uvc/UvcRecorder;->setAudioParams(IIZ)V

    const/4 v0, 0x1

    return v0
.end method

.method public prepareVideo(IIIIIIIIIII)Z
    .locals 1

    const/4 v0, 0x1

    return v0
.end method

.method public setCameraAudioRestriction(Z)V
    .locals 0

    return-void
.end method

.method public setCustomParams(Landroid/view/Surface;Landroid/util/Range;ZZ)V
    .locals 0

    return-void
.end method

.method public setNoSignal(ZLjava/lang/String;)V
    .locals 0

    return-void
.end method

.method public startPreview(Lcom/pedro/encoder/input/video/CameraHelper$Facing;)V
    .locals 0

    return-void
.end method

.method public startRecord(Ljava/io/FileDescriptor;)V
    .locals 2

    const/4 v0, 0x0

    invoke-static {p1, v0}, Lcom/sonymobile/extmonitorapp/uvc/UvcRecorder;->start(Ljava/io/FileDescriptor;Ljava/lang/Object;)V

    return-void
.end method

.method public startRecord(Ljava/io/FileDescriptor;Lcom/pedro/rtplibrary/base/recording/RecordController$Listener;)V
    .locals 1

    invoke-static {p1, p2}, Lcom/sonymobile/extmonitorapp/uvc/UvcRecorder;->start(Ljava/io/FileDescriptor;Ljava/lang/Object;)V

    return-void
.end method

.method public stopPreview()V
    .locals 0

    invoke-static {}, Lcom/sonymobile/extmonitorapp/uvc/UvcRecorder;->stop()V

    invoke-static {}, Lcom/sonymobile/extmonitorapp/uvc/UvcPreviewBridge;->pausePreview()V

    return-void
.end method

.method public stopRecord()V
    .locals 0

    invoke-static {}, Lcom/sonymobile/extmonitorapp/uvc/UvcRecorder;->stop()V

    return-void
.end method

.method public isStreaming()Z
    .locals 1

    invoke-static {}, Lcom/sonymobile/extmonitorapp/uvc/UvcStreamer;->isStreaming()Z

    move-result v0

    return v0
.end method

.method public startStream(Ljava/lang/String;)V
    .locals 3

    invoke-static {}, Lcom/sonymobile/extmonitorapp/uvc/UvcPreviewBridge;->getPreviewWidth()I

    move-result v0

    invoke-static {}, Lcom/sonymobile/extmonitorapp/uvc/UvcPreviewBridge;->getPreviewHeight()I

    move-result v1

    iget-object v2, p0, Lcom/sonymobile/extmonitorapp/uvc/UvcCamera2;->mUvcChecker:Ljava/lang/Object;

    invoke-static {p1, v2, v0, v1}, Lcom/sonymobile/extmonitorapp/uvc/UvcStreamer;->start(Ljava/lang/String;Ljava/lang/Object;II)V

    return-void
.end method

.method public stopStream()V
    .locals 0

    invoke-static {}, Lcom/sonymobile/extmonitorapp/uvc/UvcStreamer;->stop()V

    return-void
.end method
