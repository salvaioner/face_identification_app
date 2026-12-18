#!/usr/bin/env bash
set -euo pipefail

cd -- "$(dirname -- "${BASH_SOURCE[0]}")"
phase="${1:-}"
data_root="${2:-/root/new}"
python_bin="${FACEOSLAB_PYTHON:-/root/miniconda3/bin/python}"
results="${3:-./reproduction-results}"
project="./FaceOsLab"
build="$results/edgeface-build"
calibration="$results/edgeface-product-results"
independent="$results/edgeface-independent-results"
export OPENBLAS_NUM_THREADS=1

case "$phase" in
  score)
    "$python_bin" -u ./build_edgeface_gallery.py \
      --project "$project" --lfw "$data_root/enrollment_photos" \
      --recipe ./enrollment-recipe.csv --output "$build"
    "$python_bin" -u ./select_edgeface_rejection.py \
      --project "$project" --test-root "$data_root" --build "$build" \
      --manifest ./evaluation_manifest.csv --scores-only --output "$calibration"
    ;;
  calibrate)
    "$python_bin" -u ./select_edgeface_rejection.py \
      --from-scores --objective product --output "$calibration"
    "$python_bin" -u ./plot_rejection_heatmaps.py \
      --scores "$calibration/probe_scores.csv" --output "$calibration/heatmaps" \
      --threshold-range 0.35 0.65
    ;;
  test)
    "$python_bin" -u ./evaluate_fixed_rejection.py \
      --project "$project" --test-root "$data_root" --build "$build" \
      --rule "$calibration/selected_rule.json" --manifest ./independent_test_manifest.csv \
      --previous-manifest ./evaluation_manifest.csv --output "$independent"
    ;;
  *)
    printf 'Usage: bash run_experiments.sh {score|calibrate|test} [data_root] [output_directory]\n' >&2
    exit 2
    ;;
esac
