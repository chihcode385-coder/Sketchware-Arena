.class public Ldemo/databinding/ScreenBinding;
.super Ljava/lang/Object;
.implements Landroidx/viewbinding/ViewBinding;
.field public final confirmAction:Landroid/widget/Button;
.field private final rootView:Landroid/view/View;
.method public constructor <init>(Landroid/view/View;Landroid/widget/Button;)V
 .registers 3
 invoke-direct {p0}, Ljava/lang/Object;-><init>()V
 iput-object p1, p0, Ldemo/databinding/ScreenBinding;->rootView:Landroid/view/View;
 iput-object p2, p0, Ldemo/databinding/ScreenBinding;->confirmAction:Landroid/widget/Button;
 return-void
.end method
.method public static bind(Landroid/view/View;)Ldemo/databinding/ScreenBinding;
 .registers 5
 const v1, 0x7f080123
 invoke-static {p0,v1}, Landroidx/viewbinding/ViewBindings;->findChildViewById(Landroid/view/View;I)Landroid/view/View;
 move-result-object v0
 check-cast v0, Landroid/widget/Button;
 new-instance v2, Ldemo/databinding/ScreenBinding;
 invoke-direct {v2,p0,v0}, Ldemo/databinding/ScreenBinding;-><init>(Landroid/view/View;Landroid/widget/Button;)V
 return-object v2
.end method
.method public getRoot()Landroid/view/View;
 .registers 2
 iget-object v0, p0, Ldemo/databinding/ScreenBinding;->rootView:Landroid/view/View;
 return-object v0
.end method
