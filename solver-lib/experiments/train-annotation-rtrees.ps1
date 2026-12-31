param(
    [string]$Output = "solver-lib\target\ft"
)

$ErrorActionPreference = "Stop"
$root = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
Set-Location $root
if (Test-Path $Output) {
    throw "Output already exists; choose a fresh directory: $Output"
}
New-Item -ItemType Directory -Path $Output | Out-Null
$Output = (Resolve-Path $Output).Path
$jar = Join-Path $root "solver-cli\target\solver-cli-0.1.0-SNAPSHOT.jar"
if (!(Test-Path $jar)) {
    throw "Build first: mvn -DskipTests package"
}

Add-Type -AssemblyName System.Drawing
$bitmap = New-Object System.Drawing.Bitmap 600, 600
$graphics = [System.Drawing.Graphics]::FromImage($bitmap)
try {
    $graphics.Clear([System.Drawing.Color]::FromArgb(60, 110, 170))
    $colors = @("Coral", "Gold", "ForestGreen", "DarkSlateBlue", "White", "DarkRed")
    for ($i = 0; $i -lt $colors.Count; $i++) {
        $brush = New-Object System.Drawing.SolidBrush ([System.Drawing.Color]::FromName($colors[$i]))
        try {
            $graphics.FillEllipse($brush, ($i * 97) - 35, ($i * 79) - 20, 240, 240)
            $graphics.FillRectangle($brush, ($i * 131) % 500, 400 - (20 * $i), 100, 150)
        } finally {
            $brush.Dispose()
        }
    }
    $art = Join-Path $Output "art.png"
    $bitmap.Save($art, [System.Drawing.Imaging.ImageFormat]::Png)
} finally {
    $graphics.Dispose()
    $bitmap.Dispose()
}

$specs = @(
    @{ Seed = 830101; Completion = 50; Cut = "classic"; White = $true },
    @{ Seed = 830102; Completion = 25; Cut = "jittered-grid"; White = $true },
    @{ Seed = 830103; Completion = 50; Cut = "rounded"; White = $false }
)
$truths = @()
foreach ($spec in $specs) {
    $directory = Join-Path $Output ("s-" + $spec.Seed)
    $artArgs = @(if ($spec.White) { "-white" } else { "-image"; $art })
    & java -jar $jar generate scene $directory @artArgs -pieces 36 -completion $spec.Completion `
        -cut $spec.Cut -seed $spec.Seed -megapixels 0.3
    if ($LASTEXITCODE -ne 0) { throw "Scene generation failed: $($spec.Seed)" }
    $truth = @(Get-ChildItem (Join-Path $directory "synthetic\runs") `
        -Recurse -Filter "scene-ground-truth.json")
    if ($truth.Count -ne 1) { throw "Expected one scene truth for seed $($spec.Seed)" }
    $truths += $truth[0].FullName
}
$model = Join-Path $Output "rtrees-model.xml"
$classes = Join-Path $Output "trainer-classes"
New-Item -ItemType Directory -Path $classes | Out-Null
& javac -cp $jar -d $classes (Join-Path $PSScriptRoot "ForestTrainer.java")
if ($LASTEXITCODE -ne 0) { throw "Trainer compilation failed" }
& java -cp "$classes;$jar" com.jigsaw.solver.image.internal.detection.ForestTrainer $model @truths
if ($LASTEXITCODE -ne 0) { throw "RTrees training failed" }
Write-Host "Model: $model"
