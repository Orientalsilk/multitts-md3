.class public final Lg7/c;
.super Lz1/J;
.source "SourceFile"

# interfaces
.implements LV6/a;


# instance fields
.field public final d:Ljava/util/ArrayList;

.field public final e:Ljava/util/ArrayList;

.field public final f:LD6/a;

.field public g:Landroid/content/Context;


# direct methods
.method public constructor <init>(Ljava/util/ArrayList;)V
    .locals 2

    .line 1
    invoke-direct {p0}, Lz1/J;-><init>()V

    .line 2
    .line 3
    .line 4
    new-instance v0, LD6/a;

    .line 5
    .line 6
    const/4 v1, 0x5

    .line 7
    invoke-direct {v0, v1}, LD6/a;-><init>(I)V

    .line 8
    .line 9
    .line 10
    iput-object v0, p0, Lg7/c;->f:LD6/a;

    .line 11
    .line 12
    iput-object p1, p0, Lg7/c;->e:Ljava/util/ArrayList;

    .line 13
    .line 14
    new-instance v0, Ljava/util/ArrayList;

    .line 15
    .line 16
    invoke-direct {v0, p1}, Ljava/util/ArrayList;-><init>(Ljava/util/Collection;)V

    .line 17
    .line 18
    .line 19
    iput-object v0, p0, Lg7/c;->d:Ljava/util/ArrayList;

    invoke-static {p1, v0}, Lorg/nobody/multitts/cloud/ui/BookAssignUiHelper;->initGroups(Ljava/util/ArrayList;Ljava/util/ArrayList;)V

    .line 20
    .line 21
    return-void
.end method


# virtual methods
.method public final e()I
    .locals 1

    .line 1
    iget-object v0, p0, Lg7/c;->d:Ljava/util/ArrayList;

    .line 2
    .line 3
    invoke-virtual {v0}, Ljava/util/ArrayList;->size()I

    .line 4
    .line 5
    .line 6
    move-result v0

    .line 7
    return v0
.end method

.method public final g(Ljava/lang/String;Ljava/lang/String;)V
    .locals 2

    iget-object v0, p0, Lg7/c;->e:Ljava/util/ArrayList;

    iget-object v1, p0, Lg7/c;->d:Ljava/util/ArrayList;

    invoke-static {v0, v1, p2}, Lorg/nobody/multitts/cloud/ui/BookAssignUiHelper;->filterGroups(Ljava/util/ArrayList;Ljava/util/ArrayList;Ljava/lang/String;)V

    invoke-virtual {p0}, Lz1/J;->i()V

    return-void
.end method

.method public final h(I)I
    .locals 1

    iget-object v0, p0, Lg7/c;->d:Ljava/util/ArrayList;

    invoke-static {v0, p1}, Lorg/nobody/multitts/cloud/ui/BookAssignUiHelper;->getItemViewType(Ljava/util/ArrayList;I)I

    move-result v0

    return v0
.end method

.method public final n(Lz1/k0;I)V
    .locals 5

    invoke-virtual {p0, p2}, Lg7/c;->h(I)I

    move-result v0

    const/4 v1, 0x1

    if-ne v0, v1, :cond_child_bind

    iget-object v0, p1, Lz1/k0;->a:Landroid/view/View;

    iget-object v1, p0, Lg7/c;->e:Ljava/util/ArrayList;

    iget-object v2, p0, Lg7/c;->d:Ljava/util/ArrayList;

    move v3, p2

    move-object v4, p0

    invoke-static {v0, v1, v2, v3, v4}, Lorg/nobody/multitts/cloud/ui/BookAssignUiHelper;->bindHeaderView(Landroid/view/View;Ljava/util/ArrayList;Ljava/util/ArrayList;ILjava/lang/Object;)V

    return-void

    :cond_child_bind
    .line 1
    check-cast p1, Lg7/b;

    .line 2
    .line 3
    iget-object v0, p0, Lg7/c;->d:Ljava/util/ArrayList;

    .line 4
    .line 5
    invoke-virtual {v0, p2}, Ljava/util/ArrayList;->get(I)Ljava/lang/Object;

    .line 6
    .line 7
    .line 8
    move-result-object p2

    .line 9
    check-cast p2, LO6/g;

    .line 10
    .line 11
    iget-object v0, p1, Lg7/b;->v:Landroid/widget/TextView;

    .line 12
    .line 13
    invoke-static {v0, p2}, Lorg/nobody/multitts/cloud/ui/BookAssignUiHelper;->bindItemPrefixView(Landroid/widget/TextView;Ljava/lang/Object;)V

    .line 16
    .line 17
    .line 18
    iget-object v0, p1, Lg7/b;->u:Landroid/widget/TextView;

    .line 19
    .line 20
    iget-object v1, p2, LO6/g;->a:Ljava/lang/String;

    .line 21
    .line 22
    invoke-virtual {v0, v1}, Landroid/widget/TextView;->setText(Ljava/lang/CharSequence;)V

    .line 23
    .line 24
    .line 25
    iget-object v0, p1, Lg7/b;->w:Landroid/widget/TextView;

    .line 26
    .line 27
    iget-object v1, p2, LO6/g;->c:Ljava/lang/String;

    .line 28
    .line 29
    invoke-virtual {v0, v1}, Landroid/widget/TextView;->setText(Ljava/lang/CharSequence;)V

    .line 30
    .line 31
    .line 32
    new-instance v0, LM3/j;

    .line 33
    .line 34
    const/4 v1, 0x6

    .line 35
    invoke-direct {v0, v1, p0, p1}, LM3/j;-><init>(ILjava/lang/Object;Ljava/lang/Object;)V

    .line 36
    .line 37
    .line 38
    iget-object v1, p1, Lg7/b;->y:Landroid/widget/ImageButton;

    .line 39
    .line 40
    invoke-virtual {v1, v0}, Landroid/view/View;->setOnClickListener(Landroid/view/View$OnClickListener;)V

    .line 41
    .line 42
    .line 43
    new-instance v0, LZ6/f;

    .line 44
    .line 45
    const/4 v1, 0x7

    .line 46
    invoke-direct {v0, p0, v1, p1, p2}, LZ6/f;-><init>(Ljava/lang/Object;ILjava/lang/Object;Ljava/lang/Object;)V

    .line 47
    .line 48
    .line 49
    iget-object p1, p1, Lg7/b;->x:Landroid/widget/ImageButton;

    .line 50
    .line 51
    invoke-virtual {p1, v0}, Landroid/view/View;->setOnClickListener(Landroid/view/View$OnClickListener;)V

    .line 52
    .line 53
    .line 54
    return-void
.end method

.method public final o(Landroid/view/ViewGroup;I)Lz1/k0;
    .locals 3

    const/4 v0, 0x1

    if-ne p2, v0, :cond_child_create

    invoke-virtual {p1}, Landroid/view/View;->getContext()Landroid/content/Context;

    move-result-object v0

    iput-object v0, p0, Lg7/c;->g:Landroid/content/Context;

    invoke-static {p1}, Lorg/nobody/multitts/cloud/ui/BookAssignUiHelper;->createHeaderView(Landroid/view/ViewGroup;)Landroid/view/View;

    move-result-object v0

    new-instance v1, Lg7/b;

    invoke-direct {v1, v0}, Lz1/k0;-><init>(Landroid/view/View;)V

    return-object v1

    :cond_child_create
    .line 1
    invoke-virtual {p1}, Landroid/view/View;->getContext()Landroid/content/Context;

    .line 2
    .line 3
    .line 4
    move-result-object p2

    .line 5
    iput-object p2, p0, Lg7/c;->g:Landroid/content/Context;

    .line 6
    .line 7
    new-instance p2, Lg7/b;

    .line 8
    .line 9
    invoke-virtual {p1}, Landroid/view/View;->getContext()Landroid/content/Context;

    .line 10
    .line 11
    .line 12
    move-result-object v0

    .line 13
    invoke-static {v0}, Landroid/view/LayoutInflater;->from(Landroid/content/Context;)Landroid/view/LayoutInflater;

    .line 14
    .line 15
    .line 16
    move-result-object v0

    .line 17
    const v1, 0x7f0c005b

    .line 18
    .line 19
    .line 20
    const/4 v2, 0x0

    .line 21
    invoke-virtual {v0, v1, p1, v2}, Landroid/view/LayoutInflater;->inflate(ILandroid/view/ViewGroup;Z)Landroid/view/View;

    .line 22
    .line 23
    .line 24
    move-result-object p1

    .line 25
    invoke-direct {p2, p1}, Lz1/k0;-><init>(Landroid/view/View;)V

    .line 26
    .line 27
    .line 28
    const v0, 0x7f090208

    .line 29
    .line 30
    .line 31
    invoke-virtual {p1, v0}, Landroid/view/View;->findViewById(I)Landroid/view/View;

    .line 32
    .line 33
    .line 34
    move-result-object v0

    .line 35
    check-cast v0, Landroid/widget/TextView;

    .line 36
    .line 37
    iput-object v0, p2, Lg7/b;->v:Landroid/widget/TextView;

    .line 38
    .line 39
    const v0, 0x7f0901e4

    .line 40
    .line 41
    .line 42
    invoke-virtual {p1, v0}, Landroid/view/View;->findViewById(I)Landroid/view/View;

    .line 43
    .line 44
    .line 45
    move-result-object v0

    .line 46
    check-cast v0, Landroid/widget/TextView;

    .line 47
    .line 48
    iput-object v0, p2, Lg7/b;->u:Landroid/widget/TextView;

    .line 49
    .line 50
    const v0, 0x7f0902cb

    .line 51
    .line 52
    .line 53
    invoke-virtual {p1, v0}, Landroid/view/View;->findViewById(I)Landroid/view/View;

    .line 54
    .line 55
    .line 56
    move-result-object v0

    .line 57
    check-cast v0, Landroid/widget/TextView;

    .line 58
    .line 59
    iput-object v0, p2, Lg7/b;->w:Landroid/widget/TextView;

    .line 60
    .line 61
    const v0, 0x7f0900c9

    .line 62
    .line 63
    .line 64
    invoke-virtual {p1, v0}, Landroid/view/View;->findViewById(I)Landroid/view/View;

    .line 65
    .line 66
    .line 67
    move-result-object v0

    .line 68
    check-cast v0, Landroid/widget/ImageButton;

    .line 69
    .line 70
    iput-object v0, p2, Lg7/b;->x:Landroid/widget/ImageButton;

    .line 71
    .line 72
    const v0, 0x7f0900a8

    .line 73
    .line 74
    .line 75
    invoke-virtual {p1, v0}, Landroid/view/View;->findViewById(I)Landroid/view/View;

    .line 76
    .line 77
    .line 78
    move-result-object p1

    .line 79
    check-cast p1, Landroid/widget/ImageButton;

    .line 80
    .line 81
    iput-object p1, p2, Lg7/b;->y:Landroid/widget/ImageButton;

    .line 82
    .line 83
    return-object p2
.end method
