.class public Lorg/nobody/multitts/ui/voicepool/VoiceMetaTabFragment;
.super Lg0/s;
.source "VoiceMetaTabFragment.java"


# direct methods
.method public constructor <init>()V
    .locals 0

    invoke-direct {p0}, Lg0/s;-><init>()V

    return-void
.end method


# virtual methods
.method public final w(Landroid/view/LayoutInflater;Landroid/view/ViewGroup;)Landroid/view/View;
    .locals 1

    invoke-virtual {p1}, Landroid/view/LayoutInflater;->getContext()Landroid/content/Context;

    move-result-object v0

    invoke-static {v0}, Lorg/nobody/multitts/cloud/VoiceMetaStore;->buildVoiceMetaTabView(Landroid/content/Context;)Landroid/view/View;

    move-result-object v0

    return-object v0
.end method
