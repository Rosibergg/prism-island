# Matriz interna v1.3.7: prioridade unica da capsula.
# v1.4.2: locked = bloqueio EFETIVO (keyguard real OU face-confirm
# aguardando USER_PRESENT); so USER_PRESENT libera UNLOCK->IDLE.
def owner(locked=False,transition=False,music=False,otp=False,download=False,recorder=False,notif=False,muse=False):
    for name,on in [("LOCK",locked),("UNLOCK",transition),("MUSIC",music),("OTP",otp),("DOWNLOAD",download),("RECORDER",recorder),("NOTIF",notif),("MUSE",muse)]:
        if on: return name
    return "IDLE"
cases=[
 ("bloqueio",dict(locked=True,recorder=True,muse=True),"LOCK"),
 ("face confirm parcial",dict(locked=True,transition=True,muse=True),"LOCK"),
 ("desbloqueio gravando",dict(transition=True,recorder=True,muse=True),"UNLOCK"),
 ("pos-desbloqueio gravando",dict(recorder=True,muse=True),"RECORDER"),
 ("pos-desbloqueio Muse",dict(muse=True),"MUSE"),
 ("pos-desbloqueio download",dict(download=True,recorder=True),"DOWNLOAD"),
 ("pos-desbloqueio limpo",dict(),"IDLE"),
 ("musica manda",dict(music=True,otp=True,recorder=True),"MUSIC"),
 ("otp manda",dict(otp=True,download=True),"OTP"),
 ("musica+gravador",dict(music=True,recorder=True,muse=True),"MUSIC"),
 ("face-confirm aguardando USER_PRESENT",dict(locked=True,transition=True,music=True,muse=True),"LOCK"),
 ("apos USER_PRESENT (animacao)",dict(transition=True,muse=True),"UNLOCK"),
]
for name,kw,exp in cases:
    got=owner(**kw); assert got==exp,(name,got,exp); print(name,"->",got,"OK")
print("matriz 12/12")
