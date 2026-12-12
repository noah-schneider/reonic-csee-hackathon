"""Produce a continuous test capture with an independently known metric trajectory.

Run via Blender in background mode. Only RGB frames and a camera log leave
this renderer. Neither mesh geometry nor a floor plan is provided to training.
"""
import json
import math
from pathlib import Path
import random
import sys

import bpy
from mathutils import Matrix, Vector

ROOT = Path(__file__).resolve().parents[1] / "data/walkthrough"
OUT = ROOT / "frames"
OUT.mkdir(exist_ok=True, parents=True)
rng = random.Random(879)
bpy.ops.wm.read_factory_settings(use_empty=True)
scene = bpy.context.scene
scene.render.engine = "CYCLES"
prefs = bpy.context.preferences.addons["cycles"].preferences
prefs.compute_device_type = "OPTIX"
prefs.get_devices()
for device in prefs.devices:
    device.use = device.type == "OPTIX"
scene.cycles.device = "GPU"
scene.cycles.samples = 12
scene.cycles.max_bounces = 4
scene.cycles.diffuse_bounces = 2
scene.cycles.use_denoising = True
scene.cycles.denoiser = "OPTIX"
scene.cycles.use_adaptive_sampling = False
scene.cycles.sample_clamp_indirect = 4
scene.render.use_persistent_data = True
scene.render.resolution_x = 1280
scene.render.resolution_y = 720
scene.render.resolution_percentage = 100
scene.render.image_settings.file_format = "PNG"
scene.render.image_settings.color_mode = "RGB"
scene.render.image_settings.compression = 12
scene.view_settings.view_transform = "AgX"
scene.view_settings.look = "AgX - Medium High Contrast"
scene.view_settings.exposure = 0.1
world = bpy.data.worlds.new("Garden")
world.use_nodes = True
scene.world = world
env = world.node_tree.nodes.new("ShaderNodeTexEnvironment")
env.image = bpy.data.images.load(str(ROOT / "materials/meadow.hdr"))
world.node_tree.links.new(env.outputs[0], world.node_tree.nodes["Background"].inputs[0])
world.node_tree.nodes["Background"].inputs[1].default_value = 0.8
anchor = bpy.data.objects.new("Mapping", None)
scene.collection.objects.link(anchor)


def surface(name, color, texture=None, size=1, roughness=.56, metallic=0, glow=0):
    m = bpy.data.materials.new(name)
    m.use_nodes = True
    nodes, links = m.node_tree.nodes, m.node_tree.links
    bs = nodes["Principled BSDF"]
    bs.inputs["Base Color"].default_value = (*color, 1)
    bs.inputs["Roughness"].default_value = roughness
    bs.inputs["Metallic"].default_value = metallic
    if glow:
        bs.inputs["Emission Color"].default_value = (*color, 1)
        bs.inputs["Emission Strength"].default_value = glow
    if texture:
        tx = nodes.new("ShaderNodeTexImage")
        tx.image = bpy.data.images.load(str(ROOT / ("materials/" + texture + ".jpg")), check_existing=True)
        tx.projection = "BOX"
        uv = nodes.new("ShaderNodeTexCoord")
        uv.object = anchor
        scale = nodes.new("ShaderNodeVectorMath")
        scale.operation = "SCALE"
        scale.inputs["Scale"].default_value = 1 / size
        links.new(uv.outputs["Object"], scale.inputs[0])
        links.new(scale.outputs[0], tx.inputs[0])
        tint = nodes.new("ShaderNodeMixRGB")
        tint.blend_type = "MULTIPLY"
        tint.inputs[0].default_value = 1
        tint.inputs[2].default_value = (*color, 1)
        links.new(tx.outputs[0], tint.inputs[1])
        # Add static plaster variation so feature tracking can also observe walls.
        if texture == "beige_wall_002":
            noise = nodes.new("ShaderNodeTexNoise")
            noise.inputs["Scale"].default_value = 22
            noise.inputs["Detail"].default_value = 4
            links.new(uv.outputs["Object"], noise.inputs["Vector"])
            grain = nodes.new("ShaderNodeMixRGB")
            grain.blend_type = "OVERLAY"
            grain.inputs[0].default_value = .79
            links.new(tint.outputs[0], grain.inputs[1])
            links.new(noise.outputs["Fac"], grain.inputs[2])
            links.new(grain.outputs[0], bs.inputs[0])
        else:
            links.new(tint.outputs[0], bs.inputs[0])
    return m


def obj(mesh, pos, mat):
    ob = bpy.data.objects.new(mat.name, mesh)
    scene.collection.objects.link(ob)
    ob.location = pos
    ob.data.materials.append(mat)
    return ob


def box(pos, dims, mat, edge=.007):
    import bmesh
    bm = bmesh.new()
    bmesh.ops.create_cube(bm, size=1)
    bmesh.ops.scale(bm, verts=bm.verts[:], vec=Vector(dims))
    mesh = bpy.data.meshes.new("Block")
    bm.to_mesh(mesh)
    bm.free()
    ob = obj(mesh, pos, mat)
    if edge:
        bevel = ob.modifiers.new("Edge", "BEVEL")
        bevel.width = min(edge, min(dims)*.46)
        bevel.segments = 4 if edge > .03 else 2
        bevel.harden_normals = True
    return ob


def pipe(a, b, radius, mat, end_radius=None):
    import bmesh
    a, b = Vector(a), Vector(b)
    bm = bmesh.new()
    bmesh.ops.create_cone(bm, cap_ends=True, cap_tris=False, segments=32,
                         radius1=radius, radius2=end_radius if end_radius is not None else radius,
                         depth=(b-a).length)
    mesh = bpy.data.meshes.new("Cylinder")
    bm.to_mesh(mesh)
    bm.free()
    ob = obj(mesh, (a+b)/2, mat)
    ob.rotation_euler = (b-a).to_track_quat("Z", "Y").to_euler()
    return ob


def area(pos, watt, size, target, color=(1, .9, .76)):
    lamp = bpy.data.lights.new("Softbox", "AREA")
    lamp.energy = watt
    lamp.size = size
    lamp.color = color
    light = bpy.data.objects.new("Lighting", lamp)
    scene.collection.objects.link(light)
    light.location = pos
    light.rotation_euler = (Vector(target)-Vector(pos)).to_track_quat("-Z", "Y").to_euler()


def label(pos, text, size, mat):
    data = bpy.data.curves.new("Type", "FONT")
    data.body = text
    data.size = size
    data.extrude = .003
    data.align_x = "CENTER"
    data.align_y = "CENTER"
    ob = obj(data, pos, mat)
    ob.rotation_euler.x = math.pi/2


plaster = surface("Sand", (1.49,1.68,1.82), "beige_wall_002", 1.4)
white = surface("Porcelain", (.8,.84,.85))
charcoal = surface("Frame", (.035,.047,.05), roughness=.38, metallic=.35)
black = surface("Rubber", (.014,.019,.02))
slate = surface("Slate", (.06,.095,.15), roughness=.44)
stone = surface("Stone", (1.1,1.13,1.07), "stone_brick_wall_001", 2.45)
paving = surface("Paving", (.8,.87,.96), "brick_pavement", 2.1)
grass = surface("Meadow", (.62,.85,.58), "leafy_grass", 3)
oak = surface("Oak", (1.1,.97,.86), "wooden_floor_01", 3.2)
timber = surface("Walnut", (1.32,.81,.49), "wood_planks", 2.1)
brass = surface("Copper", (.65,.29,.12), roughness=.28, metallic=.62)
teal = surface("Moss", (.12,.34,.31), "rough_linen", .55)
clay = surface("Clay", (.66,.19,.075))
gold = surface("Honey", (.87,.48,.1))
sage = surface("Eucalyptus", (.14,.3,.2))
green = surface("Forest", (.042,.16,.065))
ivory = surface("Ivory", (1.12,1,.75), "rough_linen", .42)
sky = surface("Deep blue", (.026,.09,.19), roughness=.3)
red = surface("Red", (.74,.035,.01))
lamp = surface("Lamp", (1,.74,.36), glow=4)
glass = surface("Screen", (.029,.063,.071), roughness=.22, metallic=.24)
swatches = [teal, clay, gold, ivory, sky, sage, charcoal, timber]


def plant(x,y,s):
    pipe((x,y,0),(x,y,.46*s),.16*s,clay,.245*s)
    pipe((x,y,.4*s),(x,y,.47*s),.26*s,clay)
    pipe((x,y,.467*s),(x,y,.475*s),.232*s,black)
    for i in range(25):
        a = i * 2.4
        reach = s * rng.uniform(.14,.43)
        tip = (x+math.cos(a)*reach, y+math.sin(a)*reach,s*(1.55-reach/s*1.55+rng.uniform(-.12,.15)))
        tip = Vector(tip)
        mid = Vector((x,y,s*.46)).lerp(tip,.46)
        pipe((x,y,.47*s),mid,.012*s,green)
        leaf = box((tip+mid)/2,(s*.096,.02*s,(tip-mid).length),rng.choice([green,sage]),.01)
        leaf.rotation_euler = (tip-mid).to_track_quat("Z","Y").to_euler()


# Clear internal dimensions are 5.50 × 5.00 m and 3.40 × 5.00 m.
# Front wall spans y=-0.18..0, with a 1.40 m opening and a 2.35 m lintel.
box((.025,2.50,-.115),(9.47,5.48,.23),oak)
box((.025,2.5,2.94),(9.47,5.48,.18),plaster)
box((0,-3.85,-.125),(16,7.36,.22),paving)
box((0,0,-.26),(66,60,.19),grass)
for x in [-4.59,4.64]:
    box((x,2.50,1.425),(.18,5.36,2.85),plaster)
    box((x,2.50,.075),(.22,5,.15),white)
for ya,yb,zh,zmax in [(0,2.65,0,2.85),(4.15,5,0,2.85),(2.65,4.15,2.35,2.85)]:
    box((1.075,(ya+yb)/2,(zh+zmax)/2),(.15,yb-ya,zmax-zh),plaster)
for y in [2.65,4.15]:
    box((1.075,y,1.19),(.22,.075,2.38),timber)
box((1.075,3.4,2.37),(.22,1.58,.075),timber)


def facade(y, cutouts):
    left = -4.5
    for a,b,z,top in cutouts + [(4.55,4.55,0,2.85)]:
        if a>left:
            box(((a+left)/2,y,1.425),(a-left,.18,2.85),plaster)
        if b>a:
            box(((a+b)/2,y,(2.85+top)/2),(b-a,.18,2.85-top),plaster)
            if z:
                box(((a+b)/2,y,z/2),(b-a,.18,z),plaster)
                for x in [a,(a+b)/2,b]:
                    box((x,y,(z+top)/2),(.068,.206,top-z),charcoal)
                for h in [z,top,top-.38]:
                    box(((a+b)/2,y,h),(b-a,.20,.058),charcoal)
                box(((a+b)/2,y,z-.045),(b-a+.16,.32,.082),stone)
        left=b


facade(-.09,[(-4.11,-2.62,.75,2.35),(-2.1,-.70,0,2.35),(.02,.84,.75,2.35),(1.72,3.84,.85,2.35)])
facade(5.09,[(-3.76,-1.92,.76,2.37),(2.85,4.03,1.24,2.37)])
for x in [-2.143,-.657]:
    box((x,-.09,1.21),(.086,.29,2.42),charcoal)
box((-1.4,-.09,2.395),(1.57,.29,.09),charcoal)
for a,b in [(-4.65,-4.18),(-2.55,-2.21),(-.58,-.045),(.91,1.66),(3.92,4.69)]:
    n=int((b-a)/.079)
    for i in range(n):
        box((a+(i+.5)*(b-a)/n,-.21,1.414),(.059,.073,2.828),timber,.004)
box((-.32,-.27,1.7),(.38,.09,.29),charcoal)
label((-.32,-.326,1.7),"27",.205,white)
for x in (-2.32,1.25,4.35):
    box((x,-.288,2.12),(.115,.145,.27),charcoal)
    box((x,-.289,2.02),(.12,.15,.046),lamp)
for h in (.18,.44,.7):
    box((0,-.22,2.84+h*.04),(9.65,h,.06),charcoal)
# A shallow gable roof with a south-facing solar array.
angle = math.atan2(1.48,3.06)
for sign in [-1,1]:
    def roof_part(x,t,height,w,d,h,mat):
        part = box((x,2.50+sign*t*math.cos(angle),4.45-t*math.sin(angle)+height),(w,d,h),mat)
        part.rotation_euler.x = -sign*angle
    roof_part(0,1.71,0,9.94,3.43,.17,slate)
    for i in range(27):
        roof_part(-4.91+i*.378,1.71,.11,.029,3.45,.044,charcoal)
    if sign<0:
        for i in range(7):
            x=-3.53+i*1.18
            for j in range(2):
                t=.88+j*1.29
                roof_part(x,t,.165,1.157,1.26,.058,white)
                roof_part(x,t,.201,1.13,1.236,.02,sky)
                for dx in [-.28,0,.28]:
                    roof_part(x+dx,t,.216,.005,1.23,.004,slate)
for x in [-4.8,4.8]:
    pipe((x,-.18,.03),(x,-.18,2.9),.064,charcoal)
plant(-2.73,-.67,1.14)
plant(1.18,-.75,.9)
plant(4.29,-.67,1.24)
box((-1.4,-.58,.005),(1.29,.74,.025),teal)

# Living room
box((-2.74,2.38,.011),(2.65,3.55,.022),ivory)
for i in range(9):
    box((-3.83+i*.269,2.38,.024),(.025,3.48,.006),teal)
for sy in (1.11,3.68):
    for sx in (-4.2,-3.65):
        pipe((sx,sy,0),(sx,sy,.25),.036,timber)
box((-3.946,2.39,.31),(.946,2.98,.32),teal,.094)
box((-4.33,2.39,.69),(.243,2.97,.91),teal,.09)
for i in range(3):
    y=1.48+.92*i
    box((-3.845,y,.54),(.78,.89,.23),teal,.095)
    box((-4.186,y,.855),(.21,.89,.68),teal,.092).rotation_euler.y=-.12
    if i != 1:
        cushion = box((-3.963,y,.89),(.226,.56,.52),[clay,teal,gold][i],.112)
        cushion.rotation_euler = (.17-.17*i,-.26,.14)
for y in (.976,3.823):
    box((-3.95,y,.591),(1.01,.22,.711),teal,.07)
for k in range(3):
    y=1.35+k*.99
    box((-4.469,y,1.942),(.06,.753,1.067),timber)
    box((-4.43,y,1.942),(.028,.69,.998),ivory)
    for j in range(5):
        h = rng.uniform(.25,.78)
        box((-4.409,y-.245+j*.126,1.581+h/2),(.023,.12,h),rng.choice(swatches))
for z,r,mat in [(0,.25,charcoal),(.407,.475,timber)]:
    pipe((-2.99,2.52,z),(-2.99,2.52,z+.051),r,mat)
pipe((-2.99,2.52,.045),(-2.99,2.52,.438),.068,charcoal)
for i in range(3):
    box((-3,2.41,.481+i*.044),(.248,.341,.042),swatches[i]).rotation_euler.z=i*.205
pipe((-3.07,2.76,.458),(-3.07,2.76,.699),.076,white,.04)
# TV / sideboard and bookcase on the back wall
box((.842,1.33,1.572),(.105,1.70,.985),black)
box((.778,1.33,1.572),(.029,1.64,.934),glass)
box((.70,1.33,.364),(.58,2.17,.54),timber)
for i in range(3):
    box((.392,.62+i*.701,.36),(.04,.68,.49),sage)
    box((.359,.62+i*.701,.51),(.04,.19,.023),brass)
for i in range(5):
    box((-.262,4.812,.192+i*.519),(1.84,.36,.056),timber)
    if i==4:
        break
    x=-1.118
    for _ in range(13):
        w,h=rng.uniform(.06,.142),rng.uniform(.20,.42)
        box((x+w/2,4.763,.22+i*.519+h/2),(w-.004,.238,h),rng.choice(swatches))
        if rng.random()<.75:
            box((x+w/2,4.642,.244+i*.519+h*.66),(w-.012,.009,.029),ivory)
        x+=w
for x in [-1.22,.697]:
    box((x,4.816,1.161),(.067,.37,2.335),charcoal)
plant(-3.94,4.507,1.388)
pipe((-2.23,2.322,2.217),(-2.23,2.322,2.855),.012,charcoal)
pipe((-2.23,2.322,2.096),(-2.23,2.322,2.44),.376,timber,.168)
pipe((-2.23,2.322,2.089),(-2.23,2.322,2.105),.333,lamp)
# Equipment room, hot-water tank, wall-mounted control unit and laundry
box((2.85,2.5,.008),(3.4,5,.016),stone)
for x in (2.18,2.38,2.58,2.78):
    pipe((x,4.84,.27),(x,4.84,2.85),.028,brass)
    for z in (.71,1.99,2.36):
        pipe((x,4.84,z),(x,4.84,z+.043),.047,charcoal)
    box((x,4.80,.628),(.044,.075,.153),red if x<2.5 else sky)
pipe((1.77,4.46,.04),(1.77,4.46,2.12),.393,white)
for z in [.07,.15,1.974,2.076]:
    pipe((1.77,4.46,z),(1.77,4.46,z+.047),.402,charcoal)
for x in [1.71,1.862]:
    pipe((x,4.46,2.12),(x,4.46,2.46),.023,brass)
    pipe((x,4.46,2.46),(x,4.93,2.46),.023,brass)
box((1.78,4.075,1.46),(.164,.058,.277),slate)
label((1.777,4.04,1.46),"48°",.068,white)
box((2.493,4.784,1.484),(.739,.402,1.052),white,.048)
box((2.493,4.576,1.335),(.717,.021,.232),charcoal)
label((2.429,4.554,1.34),"21.5",.103,lamp)
for i in range(2):
    x=3.30+i*.678
    box((x,4.623,.49),(.652,.724,.945),white,.042)
    for off,r,mat in [(0,.25,charcoal),(.04,.224,white),(.05,.202,glass)]:
        pipe((x,4.27-off,.43),(x,4.22-off,.43),r,mat)
    box((x-.093,4.253,.83),(.323,.056,.084),charcoal)
    pipe((x+.187,4.264,.833),(x+.187,4.192,.833),.056,slate)
box((3.665,4.584,1.012),(1.476,.817,.073),timber)
box((4.412,2.427,1.645),(.252,1.316,1.15),white)
for z in (1.304,1.578,1.852):
    box((4.27,2.426,z),(.054,1.171,.177),black)
    for i in range(14):
        y=1.933+i*.0755
        box((4.233,y,z),(.064,.061,.161),white)
        box((4.194,y,z+.008),(.045,.044,.069),red if i%5==1 else sky)
for y in [1.935,2.137,2.34,2.54,2.74,2.94]:
    pipe((4.424,y,2.215),(4.424,y,2.85),.039,charcoal)
for i in range(4):
    box((1.396,1.199,.186+.557*i),(.473,1.92,.045),timber)
    for j in range(3):
        box((1.423,.647+.566*j,.388+.557*i),(.427,.476,.353),swatches[(i+j)%7],.025)
        box((1.64,.647+.566*j,.428+.557*i),(.025,.219,.124),ivory)
for y in [.243,2.162]:
    box((1.508,y,1.155),(.053,.081,2.28),charcoal)
area((-1.4,-5.95,6.42),550,6,(-1,0,1.5))
area((-1.45,2.65,2.74),188,3,(-1.5,2.6,.02))
area((-2.39,.97,2.75),74,1.85,(-2.21,4.5,1.3))
area((2.85,2.18,2.7),185,2.2,(2.81,3.52,.1),(.85,.902,1))
area((2.55,3.71,2.81),69,1.8,(2.39,4.475,.86))
sun = bpy.data.lights.new("Morning", "SUN")
sun.energy = 1.52
sun.angle = .095
light = bpy.data.objects.new("Morning",sun)
scene.collection.objects.link(light)
light.rotation_euler = Vector((.45,.64,-.93)).to_track_quat("-Z","Y").to_euler()

# Frame, x, y, z, clockwise yaw from north, pitch. One uncut moving camera.
keys = [
    (0,-5.2,-6.85,3.75,35,-14), (14,-.3,-7.2,3.44,2,-11),
    (28,4.84,-6.91,2.46,-34,-6), (38,2.82,-4.41,1.84,-35,-5),
    (50,-1.16,-2.62,1.6,-7,-5), (59,-1.57,-1.13,1.62,5,-4),
    (67,-1.38,.35,1.57,-3,-5), (75,-1.1,1.41,1.48,-23,-7),
    (86,-.82,2.58,1.51,-88,-9), (98,-1.26,3.67,1.66,-135,-13),
    (110,-2.38,3.772,1.63,-185,-9), (122,-2.27,2.179,1.54,-250,-7),
    (133,-1.86,1.35,1.571,-309,-3), (145,-1.484,2.95,1.56,-347,-5),
    (155,-.525,3.48,1.56,-285,-4), (162,.641,3.31,1.56,-263,-5),
    (171,1.857,3.337,1.486,-280,-4), (182,2.65,2.81,1.529,-357,-8),
    (191,3.573,2.262,1.49,-377,-5), (203,2.716,1.436,1.387,-335,-1),
    (215,2.21,1.814,1.63,-265,-7), (227,2.689,3.11,1.55,-197,-7),
    (238,3.59,3.581,1.64,-130,-10), (249,3.312,2.923,1.559,-86,-4),
    (258,2.11,3.363,1.49,-80,-4), (267,.727,3.35,1.5,-93,-6),
    (279,-1.216,3.318,1.46,-124,-6), (288,-1.4,2.46,1.605,-171,-3),
]


def pose(frame):
    i = next(i for i in range(len(keys)-1) if frame<=keys[i+1][0])
    a,b,c,d = keys[max(0,i-1)], keys[i], keys[i+1], keys[min(len(keys)-1,i+2)]
    t = (frame-b[0])/(c[0]-b[0])
    return [.5*(2*B + (C-A)*t + (2*A-5*B+4*C-D)*t*t + (-A+3*B-3*C+D)*t**3)
            for A,B,C,D in list(zip(a,b,c,d))[1:]]


camera = bpy.data.cameras.new("Tracked lens")
camera.lens=18.5
camera.sensor_width=36
camera.sensor_fit="HORIZONTAL"
cam = bpy.data.objects.new("Camera", camera)
scene.collection.objects.link(cam)
scene.camera = cam
args = sys.argv[sys.argv.index("--")+1:] if "--" in sys.argv else []
selected = set(map(int,args))
meta = {"width":1280, "height":720, "focal":1280*camera.lens/36, "fps":3, "poses":[]}
for frame in range(keys[-1][0]+1):
    x,y,z,yaw,pitch = pose(frame)
    rot = Matrix.Rotation(math.radians(-yaw),3,"Z") @ Matrix.Rotation(math.radians(90+pitch),3,"X")
    cam.location = (x,y,z)
    cam.rotation_euler = rot.to_euler()
    # COLMAP uses world-to-camera rotations with +Z forward and +Y down.
    w2c = Matrix.Diagonal(Vector((1,-1,-1))) @ rot.transposed()
    meta["poses"].append({"q":list(w2c.to_quaternion()),"t":list(-(w2c @ Vector((x,y,z))))})
    target = OUT / f"{frame:06}.png"
    if selected and frame not in selected:
        continue
    scene.render.filepath = str(target)
    bpy.ops.render.render(write_still=True)
    print("CAPTURE",frame,flush=True)
(ROOT / "track.json").write_text(json.dumps(meta),encoding="utf-8")
