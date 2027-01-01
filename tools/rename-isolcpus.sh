#!/usr/bin/env bash
# Marks one batch of result files as measured with isolcpus, by adding "_isolcpus" after the batch
# number in each file name. Files that are already marked are skipped, and none are overwritten.
#
# Usage: bash tools/rename-isolcpus.sh <batch number> [folder]
# The batch number is the time in the file names, such as 204627. The folder is the project's
# results folder unless another is given.
set -euo pipefail
shopt -s nullglob

if [[ $# -lt 1 || $# -gt 2 || ! $1 =~ ^[0-9]{6}$ ]]; then
  echo "Usage: $0 <six-digit batch number> [folder]" >&2
  exit 2
fi

batch=$1
folder=${2:-$(dirname "$0")/../results}
renamed=0

for file in "$folder"/*_"$batch"[_.]*; do
  name=${file##*/}
  if [[ $name == *_"$batch"_isolcpus* ]]; then
    continue
  fi
  mv -nv -- "$file" "$folder/${name/_$batch/_${batch}_isolcpus}"
  renamed=$((renamed + 1))
done

if [[ $renamed -eq 0 ]]; then
  echo "No files to rename for batch $batch in $folder" >&2
  exit 1
fi
echo "Renamed $renamed files"
