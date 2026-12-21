# Draw the same two woven strokes as the title bar at icon resolution.
Add-Type -AssemblyName System.Drawing
$bitmap=[Drawing.Bitmap]::new(128,128)
$graphics=[Drawing.Graphics]::FromImage($bitmap)
$graphics.SmoothingMode=[Drawing.Drawing2D.SmoothingMode]::AntiAlias
$graphics.Clear([Drawing.Color]::Transparent)
$fill=[Drawing.SolidBrush]::new([Drawing.ColorTranslator]::FromHtml('#141C28'))
$shape=[Drawing.Drawing2D.GraphicsPath]::new()
$shape.AddArc(0,0,44,44,180,90)
$shape.AddArc(84,0,44,44,270,90)
$shape.AddArc(84,84,44,44,0,90)
$shape.AddArc(0,84,44,44,90,90)
$shape.CloseFigure()
$graphics.FillPath($fill,$shape)
foreach($index in 0,1){
  $stroke=[Drawing.Pen]::new([Drawing.ColorTranslator]::FromHtml(@('#52DEBE','#74B3FF')[$index]),11)
  $stroke.StartCap=$stroke.EndCap=[Drawing.Drawing2D.LineCap]::Round
  $stroke.LineJoin=[Drawing.Drawing2D.LineJoin]::Round
  $points=if($index -eq 0){78,34,85,34,78}else{50,94,43,94,50}
  [Drawing.Point[]]$vertices=0..4 | ForEach-Object {[Drawing.Point]::new(16+$_*24,$points[$_])}
  $graphics.DrawLines($stroke,$vertices)
  $stroke.Dispose()
}
$stream=[IO.MemoryStream]::new()
$bitmap.Save($stream,[Drawing.Imaging.ImageFormat]::Png)
$out=[IO.BinaryWriter]::new([IO.File]::Create("$PSScriptRoot\build\studio.ico"))
$out.Write([byte[]]@(0,0,1,0,1,0,128,128,0,0,1,0,32,0))
$out.Write([int]$stream.Length)
$out.Write([int]22)
$out.Write($stream.ToArray())
$out.Dispose()
$stream.Dispose()
$shape.Dispose()
$fill.Dispose()
$graphics.Dispose()
$bitmap.Dispose()
