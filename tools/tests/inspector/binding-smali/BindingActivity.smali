.class public Ldemo/BindingActivity;
.super Landroid/app/Activity;
.field public binding:Ldemo/databinding/ScreenBinding;
.method public updateView()V
 .registers 3
 iget-object v0, p0, Ldemo/BindingActivity;->binding:Ldemo/databinding/ScreenBinding;
 iget-object v0, v0, Ldemo/databinding/ScreenBinding;->confirmAction:Landroid/widget/Button;
 const-string v1, "Updated"
 invoke-virtual {v0, v1}, Landroid/widget/Button;->setText(Ljava/lang/CharSequence;)V
 invoke-virtual {v0}, Landroid/widget/Button;->getText()Ljava/lang/CharSequence;
 return-void
.end method
.method public directView()V
 .registers 3
 const v0, 0x7f080123
 invoke-virtual {p0,v0}, Ldemo/BindingActivity;->findViewById(I)Landroid/view/View;
 move-result-object v0
 const/4 v1, 0x0
 invoke-virtual {v0,v1}, Landroid/view/View;->setVisibility(I)V
 return-void
.end method
