from pathlib import Path
import copy
import hashlib
import struct
import unittest


class Evidence(unittest.TestCase):
    def setUp(self):
        for module in ("verify_timeline","verify_quality"):
            self.assertTrue(Path(__file__).with_name(module+".py").is_file(),module)
        self.pts = [i*41708333 for i in range(605)]
        self.digest = hashlib.sha256(struct.pack("<605q",*self.pts)).hexdigest()
        self.provenance = {"apk":"a"*64,"sender":"b"*64,"source":"c"*64,"id":"run-1","generation":2}
        self.run = dict(observed=self.pts,**self.provenance,
            pairs=[[2,i//2,(i+1)//2] for i in range(1209)],
            display=[[1000000000+i*20854167,23 if i%2 else 0,128 if i%2 else 0] for i in range(1209)],
            counters=dict(decoder=0,vo=0,pending=0,unknown=0,invalid=0,missed=0),
            pixels=[[9,9,4] for _ in range(604)])

    def test_timeline(self):
        from verify_timeline import validate
        result = validate(self.run,self.pts,self.digest,self.provenance)
        self.assertEqual(result["midpoints"],604)
        self.assertAlmostEqual(result["hz"],47.952,places=3)
        for modify in (lambda r: r["counters"].pop("pending"),
                       lambda r: r["counters"].update(vo=1),
                       lambda r: r["display"].pop(),
                       lambda r: r["pairs"].__setitem__(22,[2,10,10]),
                       lambda r: r["pairs"].__setitem__(23,[1,11,12]),
                       lambda r: r["pairs"].__setitem__(25,[2,13,14]),
                       lambda r: r.update(apk="0"*64),
                       lambda r: r.update(sender="0"*64),
                       lambda r: r.update(source="0"*64),
                       lambda r: r.update(id="other"),
                       lambda r: r["display"][9].__setitem__(1,13),
                       lambda r: r["display"][1].__setitem__(2,127),
                       lambda r: r["observed"].__setitem__(3,1)):
            bad=copy.deepcopy(self.run)
            modify(bad)
            with self.assertRaises(ValueError):
                validate(bad,self.pts,self.digest,self.provenance)

    def test_quality(self):
        from verify_quality import validate
        self.assertEqual(validate(self.run)["strong"],604)
        self.run["pixels"][:3]=[[8,90,90],[90,8,90],[90,90,3]]
        self.assertEqual(validate(self.run)["strong"],601)
        self.run["pixels"].pop()
        with self.assertRaises(ValueError):validate(self.run)


if __name__=="__main__":
    unittest.main()
