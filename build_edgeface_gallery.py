"""Generate 512-dimensional LFW templates with the pretrained EdgeFace-XXS ONNX."""

import argparse
import csv
import json
from pathlib import Path
import platform

import numpy as np
import onnxruntime as ort

from edge_reproduction import EdgePipeline, read_gallery, sha256, write_gallery


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--project', type=Path, default=Path('FaceOsLab'))
    parser.add_argument('--lfw', type=Path, required=True,
                        help='Enrollment root, with original identity folders or named JPEGs in recipe mode')
    parser.add_argument('--selection', type=Path, default=Path(__file__).with_name('lfw-enrollment-selection.json'))
    parser.add_argument('--recipe', type=Path, help='Reuse the exact chosen enrollment files in a previous enrollment.csv')
    parser.add_argument('--output', type=Path, default=Path('edgeface-build'))
    parser.add_argument('--threads', type=int, default=2)
    args = parser.parse_args()
    pipeline = EdgePipeline(args.project, args.threads)
    records, roster = [], []
    if args.recipe:
        with args.recipe.open(encoding='utf-8-sig', newline='') as stream:
            roster = list(csv.DictReader(stream))
        if not roster or len({row['identity'] for row in roster}) != len(roster):
            parser.error('Expected unique identities in the enrollment recipe')
        for index, row in enumerate(roster, 1):
            if not row['chosen']:
                continue
            relative = Path(row['chosen'])
            identity = Path(row['identity'] + '.jpg')
            if len(relative.parts) != 2 or relative.is_absolute() or '..' in relative.parts or identity.name != str(identity):
                parser.error('Invalid chosen image path: ' + row['chosen'])
            path = args.lfw / relative
            if not path.is_file():
                path = args.lfw / identity
            if not path.is_file() or sha256(path) != row['image_sha256']:
                parser.error(f'Missing or changed enrollment image: {path}. '
                             f'Place the exact chosen photo at {args.lfw / relative}.')
            records.append((row['identity'], pipeline.enroll(path)))
            if index % 500 == 0:
                print(f'{index}/{len(roster)} processed, {len(records)} enrolled', flush=True)
    else:
        selection = json.loads(args.selection.read_text(encoding='utf-8'))
        if len(selection) != 5749 or len({row['identity'] for row in selection}) != 5749:
            parser.error('Expected the 5,749 unique identities in the supplied selection')
        for row in selection:
            if any(Path(row[key]).name != row[key] for key in ('identity','source','target')):
                parser.error('Invalid relative path in selection')
            if not (args.lfw / row['identity'] / row['source']).is_file():
                parser.error('Missing original enrollment image: ' + str(args.lfw / row['identity'] / row['source']))
        records, roster = generate_selection(pipeline, args.lfw, selection)

    args.output.mkdir(parents=True, exist_ok=True)
    binary = args.output / 'edgeface-fp32.bin'
    temporary = binary.with_suffix('.tmp')
    write_gallery(temporary, records)
    names, vectors = read_gallery(temporary)
    temporary.replace(binary)
    np.savez_compressed(args.output / 'edgeface_features.npz', names=np.asarray(names), features=vectors)
    roster_path = args.output / 'enrollment.csv'
    with roster_path.open('w', encoding='utf-8-sig', newline='') as stream:
        writer = csv.DictWriter(stream, fieldnames=list(roster[0]))
        writer.writeheader()
        writer.writerows(roster)
    report = dict(method='pretrained_feature_extraction', detector_sha256=sha256(pipeline.detector_path),
                  recognizer_sha256=sha256(pipeline.recognizer_path),
                  gallery_sha256=sha256(binary), roster_sha256=sha256(roster_path),
                  requested=len(roster), enrolled=len(records), dimensions=512,
                  alternate=sum(row['status']=='alternate' for row in roster),
                  failed=sum(row['status']=='failed' for row in roster) if not args.recipe else 0,
                  python=platform.python_version(), numpy=np.__version__, onnxruntime=ort.__version__, threads=args.threads)
    if args.recipe:
        report.update(recipe_sha256=sha256(args.recipe), skipped_from_reference=sum(not row['chosen'] for row in roster))
    else:
        report['selection_sha256'] = sha256(args.selection)
    (args.output/'build_report.json').write_text(json.dumps(report, indent=2), encoding='utf-8')
    print(json.dumps(report, indent=2))


def generate_selection(pipeline, lfw, selection):
    records, roster = [], []
    for index, row in enumerate(selection, 1):
        folder = lfw / row['identity']
        preferred = folder / row['source']
        options = [preferred, *[file for file in sorted(folder.glob('*.jpg')) if file != preferred]]
        record = dict(identity=Path(row['target']).stem, preferred=f"{row['identity']}/{preferred.name}",
                      chosen='', image_sha256='', status='failed')
        for candidate in options:
            try:
                vector = pipeline.enroll(candidate)
            except (OSError, ValueError):
                continue
            record.update(chosen=f"{row['identity']}/{candidate.name}", image_sha256=sha256(candidate),
                          status='primary' if candidate == preferred else 'alternate')
            records.append((record['identity'], vector))
            break
        roster.append(record)
        if index % 500 == 0:
            print(f'{index}/{len(selection)} processed, {len(records)} enrolled', flush=True)

    return records, roster


if __name__ == '__main__':
    main()
