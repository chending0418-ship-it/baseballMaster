"""Check only this campaign's approved outputs, assemble offline galleries and platform ZIPs."""
import hashlib
import html
import json
import re
import shutil
import struct
import zipfile
from pathlib import Path
from urllib.parse import quote

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[4]
OUT = ROOT / 'output/marketing/tournament-330'
PUB = OUT / 'publish'
RELEASE = ROOT / 'output/releases/3.3.0/tournament'
APP = RELEASE / 'AppStore'
CHANNELS = {
    '微信': ('微信视频号', ['微信公众号.md', '微信群与朋友圈.txt', '视频号.txt']),
    '小红书': ('小红书', ['小红书图文.txt', '小红书视频.txt']),
}


def check(ok, detail):
    if not ok:
        raise ValueError(detail)


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def dataset(path):
    return json.loads(path.read_text())


def zip_files(path, folder, files):
    with zipfile.ZipFile(path, 'w', zipfile.ZIP_DEFLATED, compresslevel=5) as z:
        for f in files:
            compression = zipfile.ZIP_STORED if f.suffix in ('.mp4', '.png') else zipfile.ZIP_DEFLATED
            z.write(f, f.relative_to(folder), compress_type=compression)
    with zipfile.ZipFile(path) as z:
        check(len(files) == len(z.namelist()) and z.testzip() is None, path)
        for file in files:
            check(z.read(file.relative_to(folder).as_posix()) == file.read_bytes(), file)
    print(path.name, len(files), digest(path))


def gallery(images, root, columns=3):
    figures = []
    for f in images:
        src = quote(str(f.relative_to(root)))
        text = html.escape(f.stem.replace('-', '  ', 1))
        figures.append(f'<a href="{src}" target="_blank"><img loading="lazy" src="{src}" alt="{text}">{text}</a>')
    return f'<div class="grid" style="--cols:{columns}">' + ''.join(figures) + '</div>'


LABELS = {
    "name-zh-Hans": "应用名称", "subtitle-zh-Hans": "副标题", "promotional-text-zh-Hans": "宣传文本",
    "whats-new-zh-Hans": "此版本的新增内容", "description-zh-Hans": "完整描述", "keywords-zh-Hans": "关键词",
    "review-notes-en": "审核备注 · 英文", "review-notes-zh-Hans": "审核备注 · 中文",
    "PRIVACY-REVIEW": "隐私与权限核对",
}


def copy_blocks(files, root):
    details = []
    for f in files:
        name = html.escape(LABELS.get(f.stem, f.stem))
        body = f.read_text().strip()
        if f.stem == '微信公众号':
            body = re.sub(r'(?m)^#{1,2} |^---\n\n|\*\*', '', body)
        content = html.escape(body)
        href = quote(str(f.relative_to(root)))
        details.append(f'<details><summary>{name}</summary><a href="{href}" target="_blank">打开原文 ↗</a>'
                       f'<button>复制全文</button><pre>{content}</pre></details>')
    return ''.join(details)


def page(path, title, sub, nav, content):
    src = (HERE / 'preview.html').read_text()
    for key, value in (('TITLE', title), ('SUBTITLE', sub), ('NAV', nav), ('BODY', content)):
        src = src.replace('{{' + key + '}}', value)
    path.write_text(src)


def campaign():
    manifest = dataset(OUT / 'posters.json')
    for name, expected in manifest['inputs'].items():
        check(digest(ROOT / '../../brand' / name) == expected, name)
    for item in dataset(OUT / 'sources.json').values():
        check(digest(ROOT / item['file']) == item['sha256'], item['file'])
    files, films, content, nav = [], [], '', ''
    for channel, (name, text_files) in CHANNELS.items():
        folder = PUB / channel
        title = '三场一届-' + name
        film = OUT / (title + '.mp4')
        info = dataset(OUT / (title + '-检查.json'))
        check(info['sha256'] == digest(film) and info['filename'] == film.name, name)
        check([info[k] for k in ('width', 'height', 'frameRate', 'duration', 'decodedFrames', 'logoHoldFrames')]
              == [1080, 1920, 30, 32, 960, 52], name)
        check(info['allTimestampsInOrder'] and info['decodedStereoSamples'] == 1536000
              and -24 < info['decodedRMSDbFS'] < -9 and info['decodedPeakDbFS'] < 0, name)
        films.append(info['sha256'])
        dest = folder / film.name
        shutil.copyfile(film, dest)
        pictures = []
        for spec in manifest['manifest']:
            if spec['channel'] != channel:
                continue
            png = folder / (spec['name'] + '.png')
            size = struct.unpack('>II', png.read_bytes()[16:24])
            check(digest(png) == spec['sha256'] and size == (spec['w'], spec['h']), png)
            if spec['name'][:2] in ('01', '02', '03', '04', '05', '06'):
                check(size == (1080, 1440), png)
            pictures.append(png)
        pictures.sort()
        check(len(set(pictures)) == (9 if channel == '微信' else 7), channel)
        texts = [folder / file for file in text_files]
        for f in texts:
            shutil.copyfile(HERE / 'copy' / f.name, f)
            if channel == '小红书':
                text = f.read_text()
                check(len(text.splitlines()[0]) <= 20 and
                      not any(s in text for s in ['3.3.0', '1.0.0', 'https://', '下载', '二维码']), f)
        bundle = [dest, *pictures, *texts]
        check(set(bundle) == {p for p in folder.iterdir() if p.is_file() and not p.name.startswith('.')}, name)
        files.extend(bundle)
        zip_files(OUT / f'三场一届-{channel}.zip', PUB, bundle)

        intro = ('从个人赛会到队内协作' if channel == '微信' else '从对手战绩到下一场赛程')
        hint = ('公众号选 07 作头图，08 用于方形分享。01 至 06 可按顺序配文，最后一张是球队赛会预览。'
                if channel == '微信' else '图文按 01 至 06 排列。视频可用竖版封面，列表用 01。')
        nav += f'<a href="#{channel}">{channel}</a>'
        content += f'''<section id="{channel}"><div class="watch">
        <video controls playsinline preload="metadata" poster="{quote(channel + '/视频封面-竖版.png')}"
            src="{quote(channel + '/' + film.name)}"></video>
        <div><small>{name}　/　32 秒</small><h2>{intro}</h2>
        <p>{hint}</p><p><a target="_blank" href="{quote(channel + '/' + film.name)}">打开视频 ↗</a></p>
        {copy_blocks(texts, PUB)}</div></div>
        {gallery(pictures[:6], PUB)}{gallery(pictures[6:], PUB)}</section>'''
    check(len(set(films)) == 2, 'Channel exports must differ')
    page(PUB / 'index.html', '三场比赛，一届赛会。', '棒球比赛记录大师　/　微信与小红书',
         nav, '<aside>功能预览 · 尚未投放。球队赛会只完成本地联调，正式版开放前请保留预览说明。</aside>' + content)
    files.append(PUB / 'index.html')
    receipt = PUB / 'SHA256SUMS.txt'
    receipt.write_text(''.join(f'{digest(f)}  {f.relative_to(PUB)}\n' for f in files))
    zip_files(OUT / '三场一届-微信与小红书.zip', PUB, files + [receipt])


def appstore():
    root = RELEASE
    menu, sections = '', ''
    for label, directory in [('iPhone 6.3 英寸', 'iPhone-6.3'), ('iPad 13 英寸', 'iPad-13'), ('iPhone 6.9 英寸', 'iPhone-6.9')]:
        shots = sorted((APP / 'screenshots' / directory).glob('*.png'))
        check(len(shots) == 6, label)
        menu += f'<a href="#{directory}">{label}</a>'
        sections += f'<section id="{directory}"><h2>{label}</h2>{gallery(shots, root)}</section>'
    menu += '<a href="#creative">标题和搜索结果</a><a href="#text">审核资料</a>'
    sections += '<section id="creative"><h2>标题和搜索结果</h2><p>按所在位置各选一张。点图片查看原尺寸。</p>'
    for label in ['标题', '搜索结果']:
        variants = sorted((APP / 'creative' / label).glob('*.png'), key=lambda f: ('3840' not in f.name, f.name))
        sections += f'<h3>{label}</h3>' + gallery(variants, root, len(variants))
    fields = ['name-zh-Hans', 'subtitle-zh-Hans', 'promotional-text-zh-Hans', 'whats-new-zh-Hans',
              'description-zh-Hans', 'keywords-zh-Hans', 'review-notes-en', 'review-notes-zh-Hans', '编辑推荐']
    texts = [APP / (name + '.txt') for name in fields]
    texts += [APP / name for name in ('APPSTORE-填写清单.md', '截图索引.md', 'PRIVACY-REVIEW.md')]
    sections += '</section><section id="text"><h2>文案与审核资料</h2>'
    sections += '<p><a href="AppStore/ReviewDemo.zip">下载审核样例 · 冬季杯</a></p>' + copy_blocks(texts, root) + '</section>'
    note = '<aside>仅适用于五入口版本。3.3.0（4）没有独立赛会页。待新构建和正式服务验证完成后再送审。</aside>'
    page(RELEASE / 'index.html', '赛会版商店素材', '棒球比赛记录大师　/　iOS 3.3.0', menu, note + sections)


if __name__ == '__main__':
    campaign()
    if (APP / 'SHA256SUMS.txt').exists():
        appstore()
