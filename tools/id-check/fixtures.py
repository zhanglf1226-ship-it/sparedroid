from PIL import Image,ImageDraw,ImageFont
for k in ['mock','negative','dark']:
 bg,fg=('black','white') if k=='dark' else ('white','black')
 im=Image.new('RGB',(1200,2670),bg);d=ImageDraw.Draw(im)
 font=lambda n:ImageFont.truetype('/usr/share/fonts/opentype/noto/NotoSansCJK-Regular.ttc',n,index=2)
 d.text((600,190),'个人信息',font=font(54),anchor='mm',fill=fg)
 for i,label in enumerate(['头像','名字','拍一拍','ID' if k!='negative' else '昵称','我的二维码','更多信息']):
  d.text((60,430+i*178),label,font=font(48),anchor='lm',fill=fg)
 d.text((1080,964),'sample_test123',anchor='rm',font=font(43),fill='#888888')
 im.save('payload/'+k+'.png')
