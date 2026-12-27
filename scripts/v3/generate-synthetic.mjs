#!/usr/bin/env node
// V3-06 交付：独立合成数据生成器（不读取 ignored fixtures/ 或任何本机凭据）。
// 产出：
//   <out>/fixtures/parcel/dataset.json   中美小包旧数据集样例（/datasets/sample?kind=PARCEL）
//   <out>/fixtures/upstream/dataset.json 原版 UPS 数据集样例（/datasets/sample?kind=UPS）
//   <out>/demo/warehouse.csv <out>/demo/bills.csv <out>/demo/rate-attachment.xlsx
// 用法：node scripts/v3/generate-synthetic.mjs [--out work/v3/synthetic] [--seed 20261227]
import fs from 'node:fs';
import path from 'node:path';
import zlib from 'node:zlib';

const args = process.argv.slice(2);
function arg(name, fallback) {
  const index = args.indexOf('--' + name);
  return index >= 0 && args[index + 1] ? args[index + 1] : fallback;
}
const outDir = path.resolve(arg('out', 'work/v3/synthetic'));
const seed = String(arg('seed', '20261227')).replace(/[^0-9A-Za-z]/g, '').slice(0, 8) || '20261227';

// 保护：拒绝覆盖非本生成器创建的既有 fixtures 目录（冻结历史夹具不可改写）。
const marker = path.join(outDir, '.v3-synthetic.json');
if (path.basename(outDir) === 'fixtures' && fs.existsSync(outDir) && !fs.existsSync(marker)) {
  console.error('拒绝写入：目标 fixtures 目录已存在且不是本生成器创建的（冻结样本不可覆盖）。请改用 --out work/v3/synthetic。');
  process.exit(2);
}

const round2 = value => Math.round(value * 100) / 100;
const pad = (value, width) => String(value).padStart(width, '0');

// ---------- 1) 中美小包旧数据集样例（PARCEL） ----------
function parcelDataset() {
  const contract = {
    contractId: `V3-CN-US-${seed}`,
    carrierId: 'V3-CARRIER-CN',
    route: 'CN-US',
    service: 'V3-STANDARD',
    currency: 'CNY',
    rateDateBasis: 'shipDate',
    volumetricDivisorCm3PerKg: 5000,
    billingIncrementGrams: 500,
    rates: [
      { rateId: `V3-RATE-A-${seed}`, from: '2026-10-01', through: '2026-10-15', first500gCents: 2880, eachExtra500gCents: 1450, remoteFeeCents: 1200 },
      { rateId: `V3-RATE-B-${seed}`, from: '2026-10-16', through: '2026-10-31', first500gCents: 3120, eachExtra500gCents: 1600, remoteFeeCents: 1400 }
    ]
  };
  const weights = [520, 730, 940, 1150, 1360, 1570, 1780, 1990];
  const shipments = [];
  const statements = [
    { statementId: `V3-ST-A-${seed}`, carrierId: contract.carrierId, servicePeriod: '2026-10-01/2026-10-15', billedOn: '2026-10-20', currency: 'CNY', lines: [] },
    { statementId: `V3-ST-B-${seed}`, carrierId: contract.carrierId, servicePeriod: '2026-10-16/2026-10-31', billedOn: '2026-11-05', currency: 'CNY', lines: [] }
  ];
  const rateFor = date => contract.rates.find(rate => rate.from <= date && rate.through >= date);
  const ratingWeight = grams => 500 + Math.ceil(Math.max(0, grams - 500) / 500) * 500;
  for (let i = 0; i < 48; i++) {
    const firstPeriod = i < 24;
    const day = firstPeriod ? 1 + (i % 15) : 16 + (i % 16);
    const shipDate = `2026-10-${pad(day, 2)}`;
    const grams = weights[i % weights.length];
    const remote = i % 9 === 0;
    const cancelled = i === 7;
    const trackingId = `V3P${seed}-${pad(i + 1, 3)}`;
    shipments.push({
      trackingId, carrierId: contract.carrierId, service: contract.service, shipDate,
      status: cancelled ? 'LABEL_CANCELLED_BEFORE_HANDOVER' : 'HANDED_OVER',
      scaleGrams: grams, lengthCm: 20, widthCm: 14, heightCm: 8, remoteAreaAuthorized: remote
    });
    const rate = rateFor(shipDate);
    const dim = (20 * 14 * 8 * 1000) / contract.volumetricDivisorCm3PerKg;
    const weight = ratingWeight(Math.max(grams, dim));
    const steps = Math.ceil(Math.max(0, Math.max(grams, dim) - 500) / 500);
    const baseCents = rate.first500gCents + steps * rate.eachExtra500gCents;
    const statement = firstPeriod ? statements[0] : statements[1];
    // 每 12 票安排一笔基础费多收 6.00 元，用于生成可申诉差额；其余保持 CLEAN。
    const overcharge = i % 12 === 3 ? 600 : 0;
    const baseLine = {
      lineId: `L${pad(i + 1, 3)}-BASE`, statementId: statement.statementId, trackingId,
      chargeCode: 'BASE', reportedGrams: weight, amountCents: cancelled ? baseCents : baseCents + overcharge
    };
    statement.lines.push(baseLine);
    if (remote) {
      const remoteOver = i === 18 ? 300 : 0;
      statement.lines.push({
        lineId: `L${pad(i + 1, 3)}-REMOTE`, statementId: statement.statementId, trackingId,
        chargeCode: 'REMOTE', reportedGrams: weight, amountCents: rate.remoteFeeCents + remoteOver
      });
    }
  }
  for (const statement of statements) statement.totalCents = statement.lines.reduce((sum, line) => sum + line.amountCents, 0);
  return { name: `V3 合成中美小包样例 ${seed}`, kind: 'PARCEL', contract, shipments, statements };
}

// ---------- 2) 原版 UPS 数据集样例（UPS） ----------
function upsDataset() {
  const carrier = 'UPS';
  const services = ['GROUND', 'SECOND_DAY_AIR', 'NEXT_DAY_AIR'];
  const serviceAdd = { GROUND: 0, SECOND_DAY_AIR: 8, NEXT_DAY_AIR: 15 };
  const zones = ['3', '8'];
  const tiers = [[1, 1], [2, 2], [3, 3], [4, 4], [5, 5], [6, 6], [7, 7], [8, 8], [9, 9], [10, 10],
    [11, 15], [16, 20], [21, 25], [26, 30], [31, 40], [41, 50], [51, 70], [71, 100], [101, 150]];
  const baseRate = (service, zone, tierMin) => round2(7.5 + Number(zone) * 0.75 + serviceAdd[service] + (tierMin - 1) * 1.1);
  const rateCard = [];
  for (const service of services) for (const zone of zones) for (const [min, max] of tiers) {
    rateCard.push({
      carrier_code: carrier, service_level: service, zone, weight_tier_min_lbs: String(min), weight_tier_max_lbs: String(max),
      contract_base_rate_usd: baseRate(service, zone, min).toFixed(2), effective_date: '2026-01-01', expiration_date: '2026-12-31'
    });
  }
  const zoneMatrix = [
    { carrier_code: carrier, origin_zip3: '917', dest_zip3: '100', zone: '8' },
    { carrier_code: carrier, origin_zip3: '917', dest_zip3: '941', zone: '3' }
  ];
  const fuel = [
    ['2026-01-26', '2026-02-01', '0.155'], ['2026-02-02', '2026-02-08', '0.1585'],
    ['2026-02-09', '2026-02-15', '0.162'], ['2026-02-16', '2026-02-22', '0.165']
  ].map(([from, to, pct]) => ({ carrier_code: carrier, week_start_date: from, week_end_date: to, fuel_surcharge_pct: pct }));
  const scans = [], edi = [], portal = [], accessorials = [];
  const weights = [4.2, 5.3, 6.4, 7.5, 8.6, 9.7, 10.8, 11.9, 3.1, 4.4, 5.6, 6.8, 7.9, 9.2, 10.4, 12.0];
  const fuelPctFor = date => Number(fuel.find(row => row.week_start_date <= date && row.week_end_date >= date).fuel_surcharge_pct);
  for (let i = 0; i < 16; i++) {
    const tracking = `1ZV3${seed}${pad(i + 1, 4)}`;
    const day = 3 + (i % 9);
    const scanTimestamp = `2026-02-${pad(day, 2)}T09:22:00`;
    const scanDate = scanTimestamp.slice(0, 10);
    const service = i % 3 === 1 ? 'NEXT_DAY_AIR' : 'GROUND';
    const zone = i % 2 === 0 ? '8' : '3';
    const destZip = zone === '8' ? '10001' : '94102';
    const weight = weights[i];
    const residential = i % 4 === 2;
    scans.push({
      package_id: `V3PKG-${pad(i + 1, 4)}`, tracking_id: tracking, carrier_code: carrier, service_level: service,
      actual_scale_weight: weight.toFixed(2), package_length_in: '10.00', package_width_in: '8.00', package_height_in: '6.00',
      origin_warehouse: 'ONT8_CALIFORNIA', origin_zip: '91761', dest_zip: destZip,
      dest_address_type: residential ? 'RESIDENTIAL' : 'COMMERCIAL', dest_address_cass_validated: true,
      scan_timestamp: scanTimestamp, dock_departure_timestamp: `2026-02-${pad(day, 2)}T11:22:00`, expected_cost: '0.00'
    });
    if (i === 15) continue; // 一张运单没有账单：AWAITING_INVOICE（待补账单）
    const rating = Math.ceil(weight); // 10x8x6/166=2.89 < weight
    const contractBase = baseRate(service, zone, rating);
    const expectedFuel = round2(contractBase * fuelPctFor(scanDate));
    const overcharge = [1, 4, 8].includes(i) ? 6 : 0;
    const base = round2(contractBase + overcharge);
    let fee = 0;
    const invoice = `V3-INV-${seed}-${pad(i + 1, 4)}`;
    if (i === 6) {
      // 商业地址却收取住宅附加费：未授权附加费 5.20。
      fee = 5.2;
      accessorials.push({
        accessorial_charge_id: `V3ACC-${pad(i + 1, 4)}-1`, tracking_id: tracking, invoice_number: invoice,
        source_channel: 'UPS_EDI', charge_line_number: 1, accessorial_code: 'RESIDENTIAL',
        accessorial_amount: fee.toFixed(2), invoice_date: `2026-02-${pad(day + 2, 2)}`
      });
    }
    const total = round2(base + expectedFuel + fee);
    edi.push({
      edi_record_id: `V3EDI-${pad(i + 1, 4)}`, tracking_id: tracking, carrier_invoice_id: invoice,
      billed_weight: (i === 2 ? weight + 2.5 : weight).toFixed(2), base_rate: base.toFixed(2),
      fuel_surcharge: expectedFuel.toFixed(2), total_billed_amount: total.toFixed(2),
      service_level_billed: service, zone_billed: Number(zone), dest_zip: destZip,
      delivery_timestamp: `2026-02-${pad(day + 1, 2)}T10:24:00`, invoice_date: `2026-02-${pad(day + 2, 2)}`,
      received_at: `2026-02-${pad(day + 2, 2)}T12:00:00`
    });
    if (i === 10) {
      // 同一运单第二张账单：重复计费碰撞。
      const dupBase = contractBase, dupFuel = expectedFuel, dupTotal = round2(dupBase + dupFuel);
      portal.push({
        portal_record_id: i + 1, tracking_id: tracking, invoice_number: `V3PORTAL-${seed}-${pad(i + 1, 4)}`, carrier_name: 'UPS',
        billed_weight: weight.toFixed(2), base_charge: dupBase.toFixed(2), fuel_surcharge: dupFuel.toFixed(2),
        grand_total: dupTotal.toFixed(2), service_level_billed: service, zone_billed: Number(zone), dest_zip: destZip,
        delivery_timestamp: `2026-02-${pad(day + 1, 2)}T10:24:00`, invoice_date: `2026-02-${pad(day + 2, 2)}`,
        extraction_timestamp: `2026-02-${pad(day + 3, 2)}T09:00:00`, extraction_source: 'PORTAL_PDF_AI'
      });
    }
  }
  return {
    name: `V3 合成 UPS 原版样例 ${seed}`, kind: 'UPS',
    tables: {
      raw_wms_package_scans: scans, raw_edi_ups_invoices: edi,
      raw_portal_extracted_invoices: portal, raw_carrier_accessorial_charges: accessorials
    },
    seeds: {
      carrier_accessorial_tariff: [{ carrier_code: 'UPS', accessorial_code: 'RESIDENTIAL', contract_amount_usd: '5.2', authorization_rule: 'DEST_ADDRESS_TYPE_RESIDENTIAL', is_fuel_surchargeable: 'false' }],
      carrier_contract_terms: [{ carrier_code: 'UPS', contract_id: `V3-UPS-${seed}`, dim_divisor: '166', effective_date: '2026-01-01', expiration_date: '2026-12-31', billing_currency: 'USD' }],
      carrier_fuel_surcharge_index: fuel,
      carrier_rate_card: rateCard,
      carrier_service_levels: [
        { carrier_code: 'UPS', service_level: 'GROUND', guaranteed_transit_hours: '120', is_gsr_eligible: 'false', service_description: 'Ground' },
        { carrier_code: 'UPS', service_level: 'SECOND_DAY_AIR', guaranteed_transit_hours: '48', is_gsr_eligible: 'false', service_description: 'Second Day Air' },
        { carrier_code: 'UPS', service_level: 'NEXT_DAY_AIR', guaranteed_transit_hours: '24', is_gsr_eligible: 'false', service_description: 'Next Day Air' }
      ],
      carrier_zone_matrix: zoneMatrix
    }
  };
}

// ---------- 3) 关系路径演示 CSV 与费率附件 XLSX ----------
const demoWarehouse = [
  '运单号,交运日期,实重克,长厘米,宽厘米,高厘米,允许偏远费,已取消',
  'V3DEMO-A,2026-10-15,500,10,10,10,是,否',
  'V3DEMO-B,2026-10-16,500,10,10,10,否,否',
  'V3DEMO-C,2026-10-17,800,10,10,10,否,否',
  ''
].join('\n');
const demoBills = [
  '账单号,行号,运单号,费目,计费克,收费分',
  'V3S1,L1,V3DEMO-A,BASE,500,6960',
  'V3S1,L2,V3DEMO-A,REMOTE,500,1500',
  'V3S1,L3,V3DEMO-B,BASE,500,6160',
  'V3S1,L4,V3DEMO-C,BASE,800,7344',
  ''
].join('\n');

function crc32(buffer) {
  let crc = 0xffffffff;
  for (let i = 0; i < buffer.length; i++) {
    crc ^= buffer[i];
    for (let bit = 0; bit < 8; bit++) crc = (crc >>> 1) ^ (0xedb88320 & -(crc & 1));
  }
  return (crc ^ 0xffffffff) >>> 0;
}
function zipStore(entries) {
  const chunks = [], central = [];
  let offset = 0;
  for (const [name, text] of entries) {
    const nameBytes = Buffer.from(name, 'utf8');
    const data = Buffer.from(text, 'utf8');
    const crc = crc32(data);
    const local = Buffer.alloc(30);
    local.writeUInt32LE(0x04034b50, 0); local.writeUInt16LE(20, 4); local.writeUInt16LE(0x0800, 6); local.writeUInt16LE(0, 8);
    local.writeUInt16LE(0, 10); local.writeUInt16LE(0, 12); local.writeUInt32LE(crc, 14);
    local.writeUInt32LE(data.length, 18); local.writeUInt32LE(data.length, 22);
    local.writeUInt16LE(nameBytes.length, 26); local.writeUInt16LE(0, 28);
    chunks.push(local, nameBytes, data);
    const dir = Buffer.alloc(46);
    dir.writeUInt32LE(0x02014b50, 0); dir.writeUInt16LE(20, 4); dir.writeUInt16LE(20, 6); dir.writeUInt16LE(0x0800, 8);
    dir.writeUInt16LE(0, 10); dir.writeUInt16LE(0, 12); dir.writeUInt16LE(0, 14); dir.writeUInt32LE(crc, 16);
    dir.writeUInt32LE(data.length, 20); dir.writeUInt32LE(data.length, 24); dir.writeUInt16LE(nameBytes.length, 28);
    dir.writeUInt16LE(0, 30); dir.writeUInt16LE(0, 32); dir.writeUInt16LE(0, 34); dir.writeUInt16LE(0, 36);
    dir.writeUInt32LE(0, 38); dir.writeUInt32LE(offset, 42);
    central.push(dir, nameBytes);
    offset += local.length + nameBytes.length + data.length;
  }
  const centralSize = central.reduce((sum, item) => sum + item.length, 0);
  const end = Buffer.alloc(22);
  end.writeUInt32LE(0x06054b50, 0); end.writeUInt16LE(0, 4); end.writeUInt16LE(0, 6);
  end.writeUInt16LE(entries.length, 8); end.writeUInt16LE(entries.length, 10);
  end.writeUInt32LE(centralSize, 12); end.writeUInt32LE(offset, 16); end.writeUInt16LE(0, 20);
  return Buffer.concat([...chunks, ...central, end]);
}
function rateAttachmentXlsx() {
  const xml = '<?xml version="1.0" encoding="UTF-8" standalone="yes"?>';
  return zipStore([
    ['[Content_Types].xml', xml + '<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/><Override PartName="/xl/worksheets/sheet1.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/></Types>'],
    ['_rels/.rels', xml + '<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/></Relationships>'],
    ['xl/workbook.xml', xml + '<workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><sheets><sheet name="Sheet1" sheetId="1" r:id="rId1"/></sheets></workbook>'],
    ['xl/_rels/workbook.xml.rels', xml + '<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/></Relationships>'],
    ['xl/worksheets/sheet1.xml', xml + '<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><dimension ref="A1:G2"/><sheetData><row r="1"><c r="A1" t="inlineStr"><is><t>字段</t></is></c><c r="B1" t="inlineStr"><is><t>值</t></is></c></row><row r="2"><c r="A2"><v>5000</v></c><c r="B2"><v>500</v></c><c r="C2"><v>56</v></c><c r="D2"><v>100</v></c><c r="E2"><v>4</v></c><c r="F2"><v>12</v></c><c r="G2"><v>8</v></c></row></sheetData></worksheet>']
  ]);
}

// ---------- 写出 ----------
fs.mkdirSync(path.join(outDir, 'fixtures', 'parcel'), { recursive: true });
fs.mkdirSync(path.join(outDir, 'fixtures', 'upstream'), { recursive: true });
fs.mkdirSync(path.join(outDir, 'demo'), { recursive: true });
const parcel = parcelDataset();
const ups = upsDataset();
fs.writeFileSync(path.join(outDir, 'fixtures', 'parcel', 'dataset.json'), JSON.stringify(parcel, null, 1), 'utf8');
fs.writeFileSync(path.join(outDir, 'fixtures', 'upstream', 'dataset.json'), JSON.stringify(ups, null, 1), 'utf8');
fs.writeFileSync(path.join(outDir, 'demo', 'warehouse.csv'), demoWarehouse, 'utf8');
fs.writeFileSync(path.join(outDir, 'demo', 'bills.csv'), demoBills, 'utf8');
fs.writeFileSync(path.join(outDir, 'demo', 'rate-attachment.xlsx'), rateAttachmentXlsx());
fs.writeFileSync(marker, JSON.stringify({
  generator: 'scripts/v3/generate-synthetic.mjs', version: 1, seed, generatedAt: new Date().toISOString(),
  files: ['fixtures/parcel/dataset.json', 'fixtures/upstream/dataset.json', 'demo/warehouse.csv', 'demo/bills.csv', 'demo/rate-attachment.xlsx']
}, null, 2), 'utf8');
console.log(JSON.stringify({
  ok: true, out: outDir, seed,
  parcelShipments: parcel.shipments.length, parcelLines: parcel.statements.reduce((n, s) => n + s.lines.length, 0),
  upsScans: ups.tables.raw_wms_package_scans.length, upsInvoices: ups.tables.raw_edi_ups_invoices.length,
  upsRateRows: ups.seeds.carrier_rate_card.length
}));
