param(
    [string[]]$Scenarios = @('a', 'b', 'c'),
    [string]$BaselineImage = 'bricklayers/user-service:labs-baseline',
    [string]$FinalImage = 'bricklayers/user-service:labs-final',
    [string]$Stages = '10,25,50,100,200'
)

. "$PSScriptRoot\lab-common.ps1"

$variants = @(
    @{ Name = 'baseline'; Image = $BaselineImage },
    @{ Name = 'final'; Image = $FinalImage }
)

try {
    foreach ($scenario in $Scenarios) {
        foreach ($variant in $variants) {
            Write-Step "Lab 10 verification: scenario $scenario, $($variant.Name) build ($($variant.Image))"
            & docker tag $variant.Image 'bricklayers/user-service:labs'
            & "$PSScriptRoot\run-load-baseline.ps1" -Experiment single -Scenario $scenario -Stages $Stages -OutDir "lab10-$($variant.Name)"
        }
    }
} finally {
    & docker tag $FinalImage 'bricklayers/user-service:labs'
    Invoke-Compose up -d --wait user-service lb | Out-Null
}
