"""Source-only proposal; import existing approved harness helpers, never run harness.
Three exact full accessibility descriptions independently bind the candidate.
Footer text can be visually ellipsized (signed PointerTileFooter maxLines=1).
No fallback to partial titles, guessing, or a click until exact unique witness.
"""
def exact_candidate_card(h,root):
    if not h.library_context(root) or h.exact(root,"text","Nothing here yet"):
        return None
    title=h.TITLE
    choose=h.direct_button(root,"content-desc","Choose "+title)
    menu=h.direct_button(root,"content-desc","Actions for "+title)
    favs=[h.direct_button(root,"content-desc",f"{prefix}{title}{suffix}") for prefix,suffix in
          (("Favorite ",""),("Remove "," from favorites"))]
    favs=[f for f in favs if f is not None]
    h.require(len(favs)<=1,"ambiguous-candidate-favorite")
    if choose is None or menu is None or len(favs)!=1:
        return None
    fav=favs[0]
    h.require(len({choose,menu,fav})==3,"ambiguous-candidate-controls")
    cl,ct,cr,cb=h.box(choose);ml,mt,mr,mb=h.box(menu);fl,ft,fr,fb=h.box(fav)
    # Match source: Actions overlays upper trailing inside preview; Favorite is
    # in the following footer (same card horizontal range); no partial text.
    h.require(cl<=ml<mr<=cr and ct<=mt<mb<=cb and
              cl-16<=fl<fr<=cr+16 and cb-8<=ft<=cb+80,
              "candidate-card-geometric-context-unconfirmed")
    # If full footer text exists (not necessarily clickable), it must align.
    exact_titles=h.exact(root,"text",title)
    h.require(len(exact_titles)<=1,"ambiguous-candidate-footer")
    if exact_titles:
        bounds=h.box(exact_titles[0])
        if bounds is None:return None
        nl,nt,nr,nb=bounds
        h.require(cl-16<=nl<nr<=cr+16 and nt>=cb-8 and nr<=fl+8 and
                  max(nt,ft)<min(nb,fb) and max(nt,ft)-cb<=80,
                  "candidate-footer-context-unconfirmed")
    return choose
