
export default interface Model {
    model:string
    can_embed:boolean
    // the model this OLS uses when a request names none; no model has it if this OLS has no default
    is_default?:boolean
}
